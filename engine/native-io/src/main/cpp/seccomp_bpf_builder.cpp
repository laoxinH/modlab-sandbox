#include "seccomp_bpf_builder.h"

#include "seccomp_raw_syscall.h"

#include <cstddef>
#include <cstdio>
#include <dlfcn.h>
#include <fcntl.h>
#include <linux/audit.h>
#include <linux/seccomp.h>
#include <string_view>
#include <sys/syscall.h>
#include <unistd.h>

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

constexpr std::size_t kMaxAllowRanges = 16;
constexpr std::uint32_t kArm64SvcZeroInsn = 0xD4000001U;
constexpr std::size_t kMaxSyscallScanInsns = 16;
constexpr std::uint64_t kFallbackSyscallStubBytes = 48;

bool EndsWith(std::string_view s, std::string_view suffix) noexcept {
    return s.size() >= suffix.size() && s.compare(s.size() - suffix.size(), suffix.size(), suffix) == 0;
}

bool ShouldAllowlistMapPath(std::string_view path) noexcept {
    return EndsWith(path, "/libc.so") ||
        EndsWith(path, "/libmodlab_io.so") ||
        EndsWith(path, "/linker64") ||
        path == "[vdso]";
}

void AppendAllowRangeExcludingLibcSyscall(
    std::vector<SeccompPcRange>& ranges,
    std::string_view map_path,
    std::uint64_t start,
    std::uint64_t end) {
    if (!EndsWith(map_path, "/libc.so")) {
        ranges.push_back(SeccompPcRange{start, end});
        return;
    }
    void* raw_fn = dlsym(RTLD_DEFAULT, "syscall");
    const auto fn_addr = reinterpret_cast<std::uint64_t>(raw_fn);
    if (fn_addr < start || fn_addr >= end || ranges.size() + 2U > kMaxAllowRanges) {
        ranges.push_back(SeccompPcRange{start, end});
        return;
    }
    std::uint64_t excl_end = fn_addr + kFallbackSyscallStubBytes;
    const auto* insns = reinterpret_cast<const std::uint32_t*>(fn_addr);
    for (std::size_t i = 0; i < kMaxSyscallScanInsns && (fn_addr + (i + 2U) * 4U) <= end; ++i) {
        if (insns[i] == kArm64SvcZeroInsn) {
            // Exclude svc #0 and the immediately following PC reported in seccomp_data.instruction_pointer.
            excl_end = fn_addr + (i + 2U) * 4U;
            break;
        }
    }
    if (excl_end > end) {
        excl_end = end;
    }
    if (fn_addr > start) {
        ranges.push_back(SeccompPcRange{start, fn_addr});
    }
    if (excl_end < end) {
        ranges.push_back(SeccompPcRange{excl_end, end});
    }
}

void EmitAllowIfPcInRange(std::vector<sock_filter>& prog, std::uint64_t start, std::uint64_t end) {
    constexpr std::uint32_t kOffPcLo = static_cast<std::uint32_t>(offsetof(struct seccomp_data, instruction_pointer));
    constexpr std::uint32_t kOffPcHi = kOffPcLo + 4U;
    const std::uint32_t s_lo = static_cast<std::uint32_t>(start & 0xFFFFFFFFULL);
    const std::uint32_t s_hi = static_cast<std::uint32_t>(start >> 32U);
    const std::uint32_t e_lo = static_cast<std::uint32_t>(end & 0xFFFFFFFFULL);
    const std::uint32_t e_hi = static_cast<std::uint32_t>(end >> 32U);

    // 11 instructions (indices 0..10); out = 11, allow = 10.
    prog.push_back(BPF_STMT(BPF_LD | BPF_W | BPF_ABS, kOffPcHi));
    prog.push_back(BPF_JUMP(BPF_JMP | BPF_JGE | BPF_K, s_hi, 0, 9));
    prog.push_back(BPF_JUMP(BPF_JMP | BPF_JGT | BPF_K, s_hi, 2, 0));
    prog.push_back(BPF_STMT(BPF_LD | BPF_W | BPF_ABS, kOffPcLo));
    prog.push_back(BPF_JUMP(BPF_JMP | BPF_JGE | BPF_K, s_lo, 0, 6));
    prog.push_back(BPF_STMT(BPF_LD | BPF_W | BPF_ABS, kOffPcHi));
    prog.push_back(BPF_JUMP(BPF_JMP | BPF_JGT | BPF_K, e_hi, 4, 0));
    prog.push_back(BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, e_hi, 0, 2));
    prog.push_back(BPF_STMT(BPF_LD | BPF_W | BPF_ABS, kOffPcLo));
    prog.push_back(BPF_JUMP(BPF_JMP | BPF_JGE | BPF_K, e_lo, 1, 0));
    prog.push_back(BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW));
}

}  // namespace

std::vector<SeccompPcRange> CollectSeccompAllowlistRanges() {
    std::vector<SeccompPcRange> ranges;
#if defined(__aarch64__)
    ranges.push_back(SeccompPcRange{
        reinterpret_cast<std::uint64_t>(modlab_raw_syscall6_start),
        reinterpret_cast<std::uint64_t>(modlab_raw_syscall6_end),
    });

    const int maps_fd = static_cast<int>(modlab_raw_syscall6(
        __NR_openat, AT_FDCWD, reinterpret_cast<long>("/proc/self/maps"), O_RDONLY | O_CLOEXEC, 0, 0, 0));
    FILE* fp = maps_fd >= 0 ? fdopen(maps_fd, "r") : nullptr;
    if (fp == nullptr) {
        if (maps_fd >= 0) {
            modlab_raw_syscall6(__NR_close, maps_fd, 0, 0, 0, 0, 0);
        }
        return ranges;
    }
    char line[1024];
    while (std::fgets(line, sizeof(line), fp) != nullptr && ranges.size() < kMaxAllowRanges) {
        unsigned long long start = 0;
        unsigned long long end = 0;
        char perms[8] = {};
        int path_offset = 0;
        if (std::sscanf(line, "%llx-%llx %7s %*x %*s %*u %n", &start, &end, perms, &path_offset) < 3) {
            continue;
        }
        if (perms[2] != 'x' || start >= end) {
            continue;
        }
        std::string_view tail(line + path_offset);
        while (!tail.empty() && (tail.back() == '\n' || tail.back() == '\r' || tail.back() == ' ')) {
            tail.remove_suffix(1);
        }
        if (ShouldAllowlistMapPath(tail)) {
            AppendAllowRangeExcludingLibcSyscall(
                ranges, tail, static_cast<std::uint64_t>(start), static_cast<std::uint64_t>(end));
        }
    }
    std::fclose(fp);
#endif
    return ranges;
}

std::vector<sock_filter> BuildArm64SeccompProgram(
    const std::vector<SeccompPcRange>& allow_ranges,
    bool trap_isolated_uid) {
    std::vector<std::uint32_t> watched = {
        __NR_openat, __NR_openat2, __NR_faccessat, __NR_faccessat2,
        __NR_newfstatat, __NR_readlinkat, __NR_statx,
    };
    if (trap_isolated_uid) {
        watched.push_back(__NR_getuid);
        watched.push_back(__NR_geteuid);
        watched.push_back(__NR_getresuid);
    }
    const std::size_t kSyscallCount = watched.size();

    std::vector<sock_filter> prog;
    prog.reserve(20 + allow_ranges.size() * 11);

    prog.push_back(BPF_STMT(BPF_LD | BPF_W | BPF_ABS, static_cast<std::uint32_t>(offsetof(struct seccomp_data, arch))));
    prog.push_back(BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, AUDIT_ARCH_AARCH64, 1, 0));
    prog.push_back(BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW));

    prog.push_back(BPF_STMT(BPF_LD | BPF_W | BPF_ABS, static_cast<std::uint32_t>(offsetof(struct seccomp_data, nr))));
    for (std::size_t i = 0; i < kSyscallCount; ++i) {
        const auto jump_to_pc_checks = static_cast<std::uint8_t>(kSyscallCount - i);
        prog.push_back(BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, watched[i], jump_to_pc_checks, 0));
    }
    prog.push_back(BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW));

    for (const auto& range : allow_ranges) {
        EmitAllowIfPcInRange(prog, range.start, range.end);
    }
    prog.push_back(BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRAP));
    return prog;
}

namespace {

struct ArtSigchainAction {
    bool (*sc_sigaction)(int, siginfo_t*, void*);
    sigset_t sc_mask;
    std::uint64_t sc_flags;
};

using AddSpecialSignalHandlerFnType = void (*)(int, ArtSigchainAction*);
using RemoveSpecialSignalHandlerFnType = void (*)(int, bool (*)(int, siginfo_t*, void*));

}  // namespace

bool InstallSeccompSigsysHandler(
    SeccompSpecialSigsysFn special_fn,
    SeccompFallbackSigsysFn fallback_fn,
    struct sigaction* prev_out,
    bool* out_used_sigchain) noexcept {
    if (out_used_sigchain != nullptr) {
        *out_used_sigchain = false;
    }
    auto add_fn = reinterpret_cast<AddSpecialSignalHandlerFnType>(dlsym(RTLD_DEFAULT, "AddSpecialSignalHandlerFn"));
    if (add_fn != nullptr && special_fn != nullptr) {
        ArtSigchainAction action = {};
        action.sc_sigaction = special_fn;
        sigemptyset(&action.sc_mask);
        action.sc_flags = SA_NODEFER;
        add_fn(SIGSYS, &action);
        if (out_used_sigchain != nullptr) {
            *out_used_sigchain = true;
        }
        return true;
    }
    struct sigaction sa = {};
    sa.sa_sigaction = fallback_fn;
    sigemptyset(&sa.sa_mask);
    sa.sa_flags = SA_SIGINFO | SA_NODEFER;
    return sigaction(SIGSYS, &sa, prev_out) == 0;
}

void UninstallSeccompSigsysHandler(
    SeccompSpecialSigsysFn special_fn,
    const struct sigaction* prev,
    bool used_sigchain) noexcept {
    if (used_sigchain) {
        auto remove_fn =
            reinterpret_cast<RemoveSpecialSignalHandlerFnType>(dlsym(RTLD_DEFAULT, "RemoveSpecialSignalHandlerFn"));
        if (remove_fn != nullptr && special_fn != nullptr) {
            remove_fn(SIGSYS, special_fn);
        }
        return;
    }
    if (prev != nullptr) {
        sigaction(SIGSYS, prev, nullptr);
    }
}

}  // namespace modlab::nativeio
