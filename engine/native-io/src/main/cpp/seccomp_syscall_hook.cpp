#include "seccomp_syscall_hook.h"

#include "native_io_status.h"
#include "guest_mount_identity.h"
#include "hook_errno_guard.h"
#include "seccomp_bpf_builder.h"
#include "seccomp_raw_syscall.h"
#include "seccomp_snapshot.h"

#include <android/log.h>
#include <atomic>
#include <cerrno>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <fcntl.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <mutex>
#include <signal.h>
#include <sstream>
#include <string>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <ucontext.h>
#include <unistd.h>
#include <vector>

#ifndef SYS_SECCOMP
#define SYS_SECCOMP 1
#endif
#ifndef SECCOMP_SET_MODE_FILTER
#define SECCOMP_SET_MODE_FILTER 1
#endif
#ifndef SECCOMP_FILTER_FLAG_TSYNC
#define SECCOMP_FILTER_FLAG_TSYNC 1
#endif
#ifndef __NR_openat2
#define __NR_openat2 437
#endif
#ifndef __NR_faccessat2
#define __NR_faccessat2 439
#endif
#ifndef __NR_statx
#define __NR_statx 291
#endif

namespace modlab::nativeio {

namespace {

constexpr const char* kLogTag = "ModLabSeccomp";
constexpr std::size_t kRingCapacity = 32;

struct RawSyscallEvent {
    std::atomic<std::uint32_t> seq{0};
    std::int32_t nr = 0;
    std::uint8_t flags = 0;  // bit0=redirected, bit1=proc_virtualized
    char path[64] = {};
};

std::atomic<bool> g_installed{false};
std::atomic<std::uint64_t> g_trap_count{0};
std::atomic<std::uint64_t> g_redirect_count{0};
std::atomic<std::uint64_t> g_proc_virt_count{0};
std::atomic<std::uint32_t> g_allow_range_count{0};
std::atomic<std::uint32_t> g_ring_cursor{0};
RawSyscallEvent g_event_ring[kRingCapacity];
struct sigaction g_prev_sigaction = {};
std::mutex g_install_mutex;

void RecordEventAsyncSafe(std::int32_t nr, const char* path, std::uint8_t flags) noexcept {
    const std::uint32_t slot = g_ring_cursor.fetch_add(1, std::memory_order_relaxed) % kRingCapacity;
    auto& ev = g_event_ring[slot];
    ev.nr = nr;
    ev.flags = flags;
    if (path != nullptr) {
        std::size_t i = 0;
        for (; i + 1 < sizeof(ev.path) && path[i] != '\0'; ++i) {
            ev.path[i] = path[i];
        }
        ev.path[i] = '\0';
    } else {
        ev.path[0] = '\0';
    }
    ev.seq.fetch_add(1, std::memory_order_release);
}

#if defined(__aarch64__)

void ResolveFdPathLocalAsyncSafe(int fd, char* out_buf, std::size_t out_cap) noexcept {
    if (out_buf == nullptr || out_cap == 0) return;
    out_buf[0] = '\0';
    if (fd < 0) return;
    char link_path[48] = "/proc/self/fd/";
    std::size_t pos = 14;
    char digits[16];
    std::size_t n_digits = 0;
    unsigned int v = static_cast<unsigned int>(fd);
    do {
        digits[n_digits++] = static_cast<char>('0' + (v % 10U));
        v /= 10U;
    } while (v > 0 && n_digits < sizeof(digits));
    while (n_digits > 0 && pos + 1 < sizeof(link_path)) link_path[pos++] = digits[--n_digits];
    link_path[pos] = '\0';
    const long n = modlab_raw_syscall6(
        __NR_readlinkat, AT_FDCWD, reinterpret_cast<long>(link_path),
        reinterpret_cast<long>(out_buf), static_cast<long>(out_cap - 1), 0, 0);
    out_buf[(n > 0 && static_cast<std::size_t>(n) < out_cap) ? static_cast<std::size_t>(n) : 0U] = '\0';
}

const char* ResolveRelativePathAsyncSafe(
    int dirfd, const char* raw_path, char* out_buf, std::size_t out_cap) noexcept {
    if (raw_path == nullptr || raw_path[0] == '/' || dirfd == AT_FDCWD || dirfd < 0) return raw_path;
    char dir_path[512];
    ResolveFdPathLocalAsyncSafe(dirfd, dir_path, sizeof(dir_path));
    if (dir_path[0] != '/') return raw_path;
    const std::size_t dlen = std::strlen(dir_path);
    const std::size_t rlen = std::strlen(raw_path);
    if (dlen + 1 + rlen >= out_cap) return raw_path;
    std::memcpy(out_buf, dir_path, dlen);
    std::size_t pos = dlen;
    if (pos == 0 || out_buf[pos - 1] != '/') out_buf[pos++] = '/';
    std::memcpy(out_buf + pos, raw_path, rlen + 1);
    return out_buf;
}

void HandleOpenatAsyncSafe(
    const SeccompFlatSnapshot& snap,
    std::uint64_t* regs) noexcept {
    const int dirfd = static_cast<int>(static_cast<std::int64_t>(regs[0]));
    const char* raw_path = reinterpret_cast<const char*>(regs[1]);
    const long flags = static_cast<long>(regs[2]);
    const long mode = static_cast<long>(regs[3]);

    char abs_buf[1024];
    const char* lookup_path = ResolveRelativePathAsyncSafe(dirfd, raw_path, abs_buf, sizeof(abs_buf));
    if (IsIsolatedDeniedAsyncSafe(snap, lookup_path)) {
        regs[0] = static_cast<std::uint64_t>(static_cast<std::int64_t>(-EACCES));
        return;
    }
    const int match_dirfd = (lookup_path != raw_path) ? AT_FDCWD : dirfd;

    SeccompProcKind proc_kind = SeccompProcKind::kNone;
    if (MatchProcPathAsyncSafe(snap, match_dirfd, lookup_path, proc_kind)) {
        int result_fd = -1;
        if (proc_kind == SeccompProcKind::kCmdline) {
            result_fd = VirtualizeProcFdAsyncSafe(snap, -1, proc_kind, lookup_path);
        } else {
            const long real_fd = modlab_raw_syscall6(
                __NR_openat, match_dirfd, reinterpret_cast<long>(lookup_path), flags, mode, 0, 0);
            result_fd = real_fd >= 0 ? VirtualizeProcFdAsyncSafe(snap, static_cast<int>(real_fd), proc_kind, lookup_path)
                                     : static_cast<int>(real_fd);
        }
        g_proc_virt_count.fetch_add(1, std::memory_order_relaxed);
        RecordEventAsyncSafe(__NR_openat, lookup_path, 0x02U);
        regs[0] = static_cast<std::uint64_t>(static_cast<std::int64_t>(result_fd));
        return;
    }

    char redirected[1024];
    const bool did_redirect = RedirectPathAsyncSafe(snap, lookup_path, redirected, sizeof(redirected));
    const char* effective = did_redirect ? redirected : raw_path;
    const long effective_dirfd = did_redirect ? AT_FDCWD : static_cast<long>(dirfd);
    if (did_redirect) g_redirect_count.fetch_add(1, std::memory_order_relaxed);
    RecordEventAsyncSafe(__NR_openat, lookup_path, did_redirect ? 0x01U : 0x00U);
    regs[0] = static_cast<std::uint64_t>(modlab_raw_syscall6(
        __NR_openat, effective_dirfd, reinterpret_cast<long>(effective), flags, mode, 0, 0));
}

void HandleReadlinkatAsyncSafe(const SeccompFlatSnapshot& snap, std::uint64_t* regs) noexcept {
    const int dirfd = static_cast<int>(static_cast<std::int64_t>(regs[0]));
    const char* raw_path = reinterpret_cast<const char*>(regs[1]);
    char* buf = reinterpret_cast<char*>(regs[2]);
    const std::size_t bufsiz = static_cast<std::size_t>(regs[3]);
    char abs_buf[1024];
    const char* lookup_path = ResolveRelativePathAsyncSafe(dirfd, raw_path, abs_buf, sizeof(abs_buf));
    if (IsIsolatedDeniedAsyncSafe(snap, lookup_path)) {
        regs[0] = static_cast<std::uint64_t>(static_cast<std::int64_t>(-EACCES));
        return;
    }
    char redirected[1024];
    const bool did_redirect = RedirectPathAsyncSafe(snap, lookup_path, redirected, sizeof(redirected));
    const char* effective = did_redirect ? redirected : raw_path;
    const long effective_dirfd = did_redirect ? AT_FDCWD : static_cast<long>(dirfd);
    if (did_redirect) g_redirect_count.fetch_add(1, std::memory_order_relaxed);
    long rc = modlab_raw_syscall6(
        __NR_readlinkat, effective_dirfd, reinterpret_cast<long>(effective),
        reinterpret_cast<long>(buf), static_cast<long>(bufsiz), 0, 0);
    std::uint8_t ev_flags = did_redirect ? 0x01U : 0x00U;
    if (rc > 0) {
        const long rewritten = RewriteReadlinkAsyncSafe(snap, dirfd, lookup_path, buf, bufsiz, rc);
        if (rewritten != rc) { g_proc_virt_count.fetch_add(1, std::memory_order_relaxed); ev_flags |= 0x02U; }
        rc = rewritten;
    }
    RecordEventAsyncSafe(__NR_readlinkat, lookup_path, ev_flags);
    regs[0] = static_cast<std::uint64_t>(rc);
}

void HandlePathAtSyscallAsyncSafe(
    const SeccompFlatSnapshot& snap,
    long nr,
    std::uint64_t* regs) noexcept {
    const int dirfd = static_cast<int>(static_cast<std::int64_t>(regs[0]));
    const char* raw_path = reinterpret_cast<const char*>(regs[1]);
    char abs_buf[1024];
    const char* lookup_path = ResolveRelativePathAsyncSafe(dirfd, raw_path, abs_buf, sizeof(abs_buf));
    if (IsIsolatedDeniedAsyncSafe(snap, lookup_path)) {
        regs[0] = static_cast<std::uint64_t>(static_cast<std::int64_t>(-EACCES));
        return;
    }
    char redirected[1024];
    const bool did_redirect = RedirectPathAsyncSafe(snap, lookup_path, redirected, sizeof(redirected));
    const char* effective = did_redirect ? redirected : raw_path;
    const long effective_dirfd = did_redirect ? AT_FDCWD : static_cast<long>(regs[0]);
    if (did_redirect) g_redirect_count.fetch_add(1, std::memory_order_relaxed);
    RecordEventAsyncSafe(static_cast<std::int32_t>(nr), lookup_path, did_redirect ? 0x01U : 0x00U);
    const long rc = modlab_raw_syscall6(
        nr, effective_dirfd, reinterpret_cast<long>(effective), static_cast<long>(regs[2]),
        static_cast<long>(regs[3]), static_cast<long>(regs[4]), static_cast<long>(regs[5]));
    if (rc == 0 && did_redirect) {
        if (nr == __NR_newfstatat) {
            ApplyGuestMountDeviceToStat(lookup_path, reinterpret_cast<struct stat*>(static_cast<std::uintptr_t>(regs[2])));
        } else if (nr == __NR_statx) {
            ApplyGuestMountDeviceToStatx(lookup_path, reinterpret_cast<struct statx*>(static_cast<std::uintptr_t>(regs[4])));
        }
    }
    regs[0] = static_cast<std::uint64_t>(rc);
}

void DispatchSeccompSigsys(siginfo_t* info, void* ucontext) noexcept {
    auto* uc = static_cast<ucontext_t*>(ucontext);
    std::uint64_t* regs = reinterpret_cast<std::uint64_t*>(uc->uc_mcontext.regs);
    const long nr = static_cast<long>(info->si_syscall);
    SuccessErrnoGuard errno_guard;
    g_trap_count.fetch_add(1, std::memory_order_relaxed);

    const SeccompFlatSnapshot* snap = LoadSeccompSnapshotAsyncSafe();
    if (snap == nullptr) {
        regs[0] = static_cast<std::uint64_t>(modlab_raw_syscall6(
            nr, static_cast<long>(regs[0]), static_cast<long>(regs[1]), static_cast<long>(regs[2]),
            static_cast<long>(regs[3]), static_cast<long>(regs[4]), static_cast<long>(regs[5])));
        errno_guard.MarkSuccess(static_cast<long>(regs[0]) >= 0);
        return;
    }

    switch (nr) {
        case __NR_openat:
            HandleOpenatAsyncSafe(*snap, regs);
            break;
        case __NR_readlinkat:
            HandleReadlinkatAsyncSafe(*snap, regs);
            break;
        case __NR_openat2:
        case __NR_faccessat:
        case __NR_faccessat2:
        case __NR_newfstatat:
        case __NR_statx:
            HandlePathAtSyscallAsyncSafe(*snap, nr, regs);
            break;
        case __NR_getuid:
        case __NR_geteuid:
            regs[0] = snap->isolated_uid > 0 ? static_cast<std::uint64_t>(snap->isolated_uid)
                : static_cast<std::uint64_t>(modlab_raw_syscall6(nr, 0, 0, 0, 0, 0, 0));
            break;
        case __NR_getresuid:
            if (snap->isolated_uid > 0) {
                const auto v = static_cast<uid_t>(snap->isolated_uid);
                if (regs[0] != 0) *reinterpret_cast<uid_t*>(regs[0]) = v;
                if (regs[1] != 0) *reinterpret_cast<uid_t*>(regs[1]) = v;
                if (regs[2] != 0) *reinterpret_cast<uid_t*>(regs[2]) = v;
                regs[0] = 0;
            } else {
                regs[0] = static_cast<std::uint64_t>(modlab_raw_syscall6(
                    nr, static_cast<long>(regs[0]), static_cast<long>(regs[1]), static_cast<long>(regs[2]), 0, 0, 0));
            }
            break;
        default:
            regs[0] = static_cast<std::uint64_t>(modlab_raw_syscall6(
                nr, static_cast<long>(regs[0]), static_cast<long>(regs[1]), static_cast<long>(regs[2]),
                static_cast<long>(regs[3]), static_cast<long>(regs[4]), static_cast<long>(regs[5])));
            break;
    }
    errno_guard.MarkSuccess(static_cast<long>(regs[0]) >= 0);
}

bool SigsysSpecialHandler(int /*sig*/, siginfo_t* info, void* ucontext) noexcept {
    if (info == nullptr || ucontext == nullptr || info->si_code != SYS_SECCOMP) {
        return false;
    }
    DispatchSeccompSigsys(info, ucontext);
    return true;
}

void SigsysHandler(int sig, siginfo_t* info, void* ucontext) noexcept {
    if (SigsysSpecialHandler(sig, info, ucontext)) {
        return;
    }
    if ((g_prev_sigaction.sa_flags & SA_SIGINFO) != 0 && g_prev_sigaction.sa_sigaction != nullptr) {
        g_prev_sigaction.sa_sigaction(sig, info, ucontext);
    } else if (g_prev_sigaction.sa_handler != nullptr &&
               g_prev_sigaction.sa_handler != SIG_DFL &&
               g_prev_sigaction.sa_handler != SIG_IGN) {
        g_prev_sigaction.sa_handler(sig);
    }
}

#endif

}  // namespace

int SeccompSyscallHook::Install(std::string_view guest_cmdline, bool debug) noexcept {
#if !defined(__aarch64__)
    (void)guest_cmdline;
    (void)debug;
    return kStatusBackendUnsupported;
#else
    std::lock_guard<std::mutex> lock(g_install_mutex);
    const SeccompFlatSnapshot* snap = PublishSeccompSnapshot(guest_cmdline);
    if (snap == nullptr) {
        return kStatusRuleSyncFailed;
    }
    if (g_installed.load(std::memory_order_acquire)) {
        return kStatusOk;
    }

    const std::vector<SeccompPcRange> allow_ranges = CollectSeccompAllowlistRanges();
    std::vector<sock_filter> filter = BuildArm64SeccompProgram(allow_ranges, snap->isolated_uid > 0);
    if (filter.size() > 4096U) return kStatusHookInstallFailed;
    bool used_sigchain = false;
    if (!InstallSeccompSigsysHandler(SigsysSpecialHandler, SigsysHandler, &g_prev_sigaction, &used_sigchain)) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "SIGSYS handler install failed errno=%d", errno);
        return kStatusHookInstallFailed;
    }
    prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0);
    struct sock_fprog prog = {static_cast<unsigned short>(filter.size()), filter.data()};
    long rc = -1;
    for (int attempt = 0; attempt < 3; ++attempt) {
        rc = syscall(SYS_seccomp, SECCOMP_SET_MODE_FILTER, SECCOMP_FILTER_FLAG_TSYNC, &prog);
        if (rc == 0 || (rc < 0 && errno != EAGAIN)) break;
    }
    if (rc != 0) {
        const int tsync_err = rc < 0 ? errno : static_cast<int>(rc);
        rc = syscall(SYS_seccomp, SECCOMP_SET_MODE_FILTER, 0, &prog);
        if (rc != 0) {
            UninstallSeccompSigsysHandler(SigsysSpecialHandler, &g_prev_sigaction, used_sigchain);
            __android_log_print(
                ANDROID_LOG_ERROR, kLogTag, "seccomp install failed (tsync=%d fallback=%d)", tsync_err, errno);
            return kStatusHookInstallFailed;
        }
        __android_log_print(ANDROID_LOG_WARN, kLogTag, "seccomp TSYNC unavailable (%d)", tsync_err);
    }

    g_allow_range_count.store(static_cast<std::uint32_t>(allow_ranges.size()), std::memory_order_release);
    g_installed.store(true, std::memory_order_release);
    __android_log_print(
        ANDROID_LOG_INFO, kLogTag,
        "ARM64 seccomp-bpf installed (insns=%zu allowRanges=%zu sigchain=%d rules=%u hideTokens=%u debug=%d)",
        filter.size(), allow_ranges.size(), used_sigchain ? 1 : 0,
        static_cast<unsigned>(snap->rule_count), static_cast<unsigned>(snap->hide_token_count), debug ? 1 : 0);
    return kStatusOk;
#endif
}

int SeccompSyscallHook::RefreshSnapshot(std::string_view guest_cmdline) noexcept {
    return PublishSeccompSnapshot(guest_cmdline) != nullptr ? kStatusOk : kStatusRuleSyncFailed;
}
bool SeccompSyscallHook::IsInstalled() const noexcept { return g_installed.load(std::memory_order_acquire); }
SeccompStats SeccompSyscallHook::GetStats() const noexcept {
    return SeccompStats{
        g_installed.load(std::memory_order_acquire), g_trap_count.load(std::memory_order_relaxed),
        g_redirect_count.load(std::memory_order_relaxed), g_proc_virt_count.load(std::memory_order_relaxed),
        g_allow_range_count.load(std::memory_order_relaxed),
    };
}
std::string SeccompSyscallHook::DumpRecentEvents() const {
    std::ostringstream oss;
    const std::uint32_t total = g_ring_cursor.load(std::memory_order_acquire);
    const std::uint32_t count = total < kRingCapacity ? total : static_cast<std::uint32_t>(kRingCapacity);
    const std::uint32_t start = total >= count ? (total - count) : 0U;
    for (std::uint32_t i = 0; i < count; ++i) {
        const auto& ev = g_event_ring[(start + i) % kRingCapacity];
        if (ev.seq.load(std::memory_order_acquire) == 0) continue;
        if (i > 0) oss << ';';
        oss << "nr=" << ev.nr << ",f=" << static_cast<unsigned>(ev.flags) << ",p=" << ev.path;
    }
    return oss.str();
}
SeccompSyscallHook& GetSeccompSyscallHook() noexcept { static SeccompSyscallHook instance; return instance; }

}  // namespace modlab::nativeio
