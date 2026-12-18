#include "proc_virtualizer.h"

#include "native_io_status.h"
#include "path_redirector.h"
#include "proc_content_filter.h"
#include "seccomp_snapshot.h"

#include <algorithm>
#include <cerrno>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>

#ifndef MFD_CLOEXEC
#define MFD_CLOEXEC 0x0001U
#endif

namespace modlab::nativeio {

namespace {

constexpr const char* kMemfdLabel = "dalvik-jit-code-cache";
constexpr std::size_t kTaskCommMaxLen = 15;

bool WriteAllRaw(int fd, std::string_view data) noexcept {
    std::size_t offset = 0;
    while (offset < data.size()) {
        const ssize_t n = static_cast<ssize_t>(
            syscall(SYS_write, fd, data.data() + offset, data.size() - offset));
        if (n < 0) {
            if (errno == EINTR) {
                continue;
            }
            return false;
        }
        if (n == 0) {
            return false;
        }
        offset += static_cast<std::size_t>(n);
    }
    return syscall(SYS_lseek, fd, 0, SEEK_SET) == 0;
}

void SortPairsLongestFirst(std::vector<std::pair<std::string, std::string>>& pairs) {
    pairs.erase(
        std::remove_if(
            pairs.begin(),
            pairs.end(),
            [](const auto& item) { return item.first.empty() || item.first == item.second; }),
        pairs.end());
    std::sort(pairs.begin(), pairs.end(), [](const auto& a, const auto& b) {
        if (a.first.size() != b.first.size()) {
            return a.first.size() > b.first.size();
        }
        return a.first < b.first;
    });
}

}  // namespace

ProcVirtualizer::ProcVirtualizer() noexcept : snapshot_(std::make_shared<const ProcStealthSnapshot>()) {}

int ProcVirtualizer::Configure(ProcStealthSnapshot config) noexcept {
    try {
        config.hide_tokens.erase(
            std::remove_if(
                config.hide_tokens.begin(),
                config.hide_tokens.end(),
                [](const std::string& token) { return token.empty(); }),
            config.hide_tokens.end());
        SortPairsLongestFirst(config.path_rewrites);
        SortPairsLongestFirst(config.reverse_readlink_rewrites);
        config.line_identity_rewrites.clear();
        for (const auto& [from, to] : config.path_rewrites) {
            if (!from.empty() && !to.empty()) {
                config.line_identity_rewrites.push_back(ProcLineIdentityRewrite{from, to});
            }
        }
        std::sort(
            config.line_identity_rewrites.begin(),
            config.line_identity_rewrites.end(),
            [](const ProcLineIdentityRewrite& a, const ProcLineIdentityRewrite& b) {
                return a.source_path.size() > b.source_path.size();
            });
        if (config.process_short_name.size() > kTaskCommMaxLen) {
            config.process_short_name =
                config.process_short_name.substr(config.process_short_name.size() - kTaskCommMaxLen);
        }

        auto next = std::make_shared<const ProcStealthSnapshot>(std::move(config));
        std::atomic_store_explicit(&snapshot_, std::move(next), std::memory_order_release);
        stealth_enabled_.store(true, std::memory_order_release);
        return kStatusOk;
    } catch (const std::bad_alloc&) {
        return kStatusOutOfMemory;
    } catch (...) {
        return kStatusRuleSyncFailed;
    }
}

void ProcVirtualizer::Clear() noexcept {
    stealth_enabled_.store(false, std::memory_order_release);
    try {
        auto empty = std::make_shared<const ProcStealthSnapshot>();
        std::atomic_store_explicit(&snapshot_, std::move(empty), std::memory_order_release);
    } catch (...) {
        std::atomic_store_explicit(&snapshot_, std::shared_ptr<const ProcStealthSnapshot>(), std::memory_order_release);
    }
    std::lock_guard<std::mutex> lock(fd_mutex_);
    virtual_fds_.clear();
    has_tracked_fds_.store(false, std::memory_order_release);
}

int ProcVirtualizer::SetProcessShortName(std::string_view name) noexcept {
    if (name.empty()) {
        return kStatusInvalidArgument;
    }
    const std::string_view trimmed =
        name.size() > kTaskCommMaxLen ? name.substr(name.size() - kTaskCommMaxLen) : name;
    char comm[kTaskCommMaxLen + 1];
    std::memcpy(comm, trimmed.data(), trimmed.size());
    comm[trimmed.size()] = '\0';
    if (prctl(PR_SET_NAME, comm, 0, 0, 0) != 0) {
        return errno > 0 ? -errno : kStatusRuleSyncFailed;
    }
    return kStatusOk;
}

int ProcVirtualizer::SetProcessDumpable(bool dumpable) noexcept {
    if (prctl(PR_SET_DUMPABLE, dumpable ? 1L : 0L, 0, 0, 0) != 0) {
        return errno > 0 ? -errno : kStatusRuleSyncFailed;
    }
    return kStatusOk;
}

bool ProcVirtualizer::IsEnabled() const noexcept {
    return stealth_enabled_.load(std::memory_order_acquire);
}

bool ProcVirtualizer::MatchProcFile(const char* path, ProcFileKind& out_kind) const noexcept {
    out_kind = ProcFileKind::kNone;
    if (!IsEnabled() || path == nullptr || path[0] != '/' || path[1] != 'p') {
        return false;
    }
    std::string_view leaf;
    if (!MatchProcSelfOrPidPrefix(path, leaf)) {
        return false;
    }
    if (leaf == "maps") {
        out_kind = ProcFileKind::kMaps;
        return true;
    }
    if (leaf == "smaps") {
        out_kind = ProcFileKind::kSmaps;
        return true;
    }
    if (leaf == "mountinfo") {
        out_kind = ProcFileKind::kMountInfo;
        return true;
    }
    if (leaf == "status") {
        out_kind = ProcFileKind::kStatus;
        return true;
    }
    if (leaf == "cmdline") {
        out_kind = ProcFileKind::kCmdline;
        return true;
    }
    return false;
}

int ProcVirtualizer::VirtualizeOpenedFd(int real_fd, ProcFileKind kind, const char* orig_path) noexcept {
    if (real_fd < 0 || kind == ProcFileKind::kNone) {
        return real_fd;
    }
    auto snap = LoadSnapshot();
    if (!snap) {
        return real_fd;
    }

    try {
        std::string raw;
        raw.reserve(32768);
        char buf[8192];
        for (;;) {
            const ssize_t n = static_cast<ssize_t>(syscall(SYS_read, real_fd, buf, sizeof(buf)));
            if (n < 0 && errno == EINTR) {
                continue;
            }
            if (n <= 0) {
                break;
            }
            raw.append(buf, static_cast<std::size_t>(n));
        }

        const std::string filtered = FilterProcContent(raw, kind, *snap);
        const int vfd = CreateVirtualFdWithContent(filtered, *snap);
        if (vfd >= 0) {
            syscall(SYS_close, real_fd);
            TrackVirtualFd(vfd, kind, orig_path);
            return vfd;
        }
    } catch (...) {
        // Fall back to real_fd on OOM.
    }
    syscall(SYS_lseek, real_fd, 0, SEEK_SET);
    return real_fd;
}

FILE* ProcVirtualizer::VirtualizeOpenedFile(FILE* real_fp, ProcFileKind kind, const char* mode, const char* orig_path) noexcept {
    if (real_fp == nullptr || kind == ProcFileKind::kNone || mode == nullptr) {
        return real_fp;
    }
    auto snap = LoadSnapshot();
    if (!snap) {
        return real_fp;
    }

    try {
        std::string raw;
        raw.reserve(32768);
        char buf[8192];
        for (;;) {
            const std::size_t n = std::fread(buf, 1, sizeof(buf), real_fp);
            if (n > 0) {
                raw.append(buf, n);
            }
            if (n < sizeof(buf)) {
                break;
            }
        }

        const std::string filtered = FilterProcContent(raw, kind, *snap);
        const int vfd = CreateVirtualFdWithContent(filtered, *snap);
        if (vfd >= 0) {
            FILE* vfp = fdopen(vfd, mode);
            if (vfp != nullptr) {
                std::fclose(real_fp);
                TrackVirtualFd(vfd, kind, orig_path);
                return vfp;
            }
            syscall(SYS_close, vfd);
        }
    } catch (...) {
        // Fall back to real_fp on OOM.
    }
    std::rewind(real_fp);
    return real_fp;
}

void ProcVirtualizer::OnFdClosed(int fd) noexcept {
    if (fd < 0) {
        return;
    }
    OnSeccompVirtualFdClosed(fd);
    if (!has_tracked_fds_.load(std::memory_order_acquire)) {
        return;
    }
    std::lock_guard<std::mutex> lock(fd_mutex_);
    virtual_fds_.erase(fd);
    virtual_fd_paths_.erase(fd);
    if (virtual_fds_.empty()) {
        has_tracked_fds_.store(false, std::memory_order_release);
    }
}

namespace {
std::string_view ProcLeafName(ProcFileKind kind) noexcept {
    switch (kind) {
        case ProcFileKind::kMaps:
            return "maps";
        case ProcFileKind::kSmaps:
            return "smaps";
        case ProcFileKind::kMountInfo:
            return "mountinfo";
        case ProcFileKind::kStatus:
            return "status";
        case ProcFileKind::kCmdline:
            return "cmdline";
        case ProcFileKind::kNone:
        default:
            return {};
    }
}

bool BuildCanonicalProcPathForOrig(
    const char* orig_path,
    ProcFileKind kind,
    ResolvedPath& out) noexcept {
    const std::string_view leaf = ProcLeafName(kind);
    if (orig_path == nullptr || leaf.empty()) {
        return false;
    }
    const std::string_view path(orig_path);
    const std::size_t fd_pos = path.rfind("/fd/");
    if (fd_pos == std::string_view::npos) {
        return false;
    }
    return out.AssignConcat(path.substr(0, fd_pos + 1), leaf);
}
}  // namespace

ssize_t ProcVirtualizer::RewriteReadlinkResult(
    const char* orig_path,
    char* buf,
    std::size_t bufsiz,
    ssize_t orig_len) noexcept {
    if (!IsEnabled() || orig_len <= 0 || buf == nullptr || bufsiz == 0) {
        return orig_len;
    }
    auto snap = LoadSnapshot();
    if (!snap) {
        return orig_len;
    }

    const std::string_view real_target(buf, static_cast<std::size_t>(orig_len));

    int queried_fd = -1;
    if (ParseProcFdNumber(orig_path, queried_fd)) {
        const bool is_memfd = real_target.size() >= 7 && real_target.compare(0, 7, "/memfd:") == 0;
        const bool is_temp_fallback =
            !snap->temp_fallback_dir.empty() && PathRedirector::HasPathPrefix(real_target, snap->temp_fallback_dir);

        if (is_memfd || is_temp_fallback) {
            ProcFileKind kind = ProcFileKind::kNone;
            {
                std::lock_guard<std::mutex> lock(fd_mutex_);
                auto it = virtual_fds_.find(queried_fd);
                if (it != virtual_fds_.end()) {
                    kind = it->second;
                }
            }
            if (kind == ProcFileKind::kNone) {
                const SeccompProcKind sc_kind = LookupSeccompVirtualFd(queried_fd);
                if (sc_kind != SeccompProcKind::kNone) {
                    kind = static_cast<ProcFileKind>(static_cast<std::uint8_t>(sc_kind));
                }
            }
            if (kind != ProcFileKind::kNone) {
                ResolvedPath canonical;
                bool has_canonical = false;
                {
                    std::lock_guard<std::mutex> lock(fd_mutex_);
                    auto path_it = virtual_fd_paths_.find(queried_fd);
                    if (path_it != virtual_fd_paths_.end()) {
                        has_canonical = canonical.Assign(path_it->second);
                    }
                }
                if (!has_canonical) {
                    has_canonical = BuildCanonicalProcPathForOrig(orig_path, kind, canonical);
                }
                const std::string_view spoofed = has_canonical
                    ? canonical.View()
                    : CanonicalProcSelfPath(kind);
                const std::size_t copy_len = std::min(spoofed.size(), bufsiz);
                std::memcpy(buf, spoofed.data(), copy_len);
                if (copy_len < static_cast<std::size_t>(orig_len)) {
                    std::memset(buf + copy_len, 0, static_cast<std::size_t>(orig_len) - copy_len);
                }
                return static_cast<ssize_t>(copy_len);
            }
        } else {
            OnFdClosed(queried_fd);
        }
    }

    for (const auto& [sandbox_prefix, virtual_prefix] : snap->reverse_readlink_rewrites) {
        if (!PathRedirector::HasPathPrefix(real_target, sandbox_prefix)) {
            continue;
        }
        const std::string_view suffix = real_target.substr(sandbox_prefix.size());
        ResolvedPath rewritten;
        if (!rewritten.AssignConcat(virtual_prefix, suffix)) {
            return orig_len;
        }
        const std::size_t copy_len = std::min(rewritten.Size(), bufsiz);
        std::memcpy(buf, rewritten.c_str(), copy_len);
        if (copy_len < static_cast<std::size_t>(orig_len)) {
            std::memset(buf + copy_len, 0, static_cast<std::size_t>(orig_len) - copy_len);
        }
        return static_cast<ssize_t>(copy_len);
    }

    return orig_len;
}

std::shared_ptr<const ProcStealthSnapshot> ProcVirtualizer::LoadSnapshot() const noexcept {
    return std::atomic_load_explicit(&snapshot_, std::memory_order_acquire);
}

int ProcVirtualizer::CreateVirtualFdWithContent(std::string_view content, const ProcStealthSnapshot& snap) noexcept {
    int vfd = static_cast<int>(syscall(SYS_memfd_create, kMemfdLabel, MFD_CLOEXEC));
    if (vfd < 0 && !snap.temp_fallback_dir.empty()) {
        const std::uint64_t seq = temp_seq_.fetch_add(1, std::memory_order_relaxed);
        char suffix[64];
        const int n = std::snprintf(
            suffix, sizeof(suffix), "/.ml_proc_%d_%llu", static_cast<int>(getpid()), static_cast<unsigned long long>(seq));
        if (n > 0) {
            ResolvedPath tmp_path;
            if (tmp_path.AssignConcat(snap.temp_fallback_dir, std::string_view(suffix, static_cast<std::size_t>(n)))) {
                vfd = static_cast<int>(
                    syscall(SYS_openat, AT_FDCWD, tmp_path.c_str(), O_RDWR | O_CREAT | O_EXCL | O_CLOEXEC, 0600));
                if (vfd >= 0) {
                    syscall(SYS_unlinkat, AT_FDCWD, tmp_path.c_str(), 0);
                }
            }
        }
    }
    if (vfd < 0) {
        return -1;
    }
    if (!WriteAllRaw(vfd, content)) {
        syscall(SYS_close, vfd);
        return -1;
    }
    return vfd;
}

void ProcVirtualizer::TrackVirtualFd(int fd, ProcFileKind kind, const char* orig_path) noexcept {
    try {
        std::lock_guard<std::mutex> lock(fd_mutex_);
        virtual_fds_[fd] = kind;
        if (orig_path != nullptr && orig_path[0] != '\0') {
            virtual_fd_paths_[fd] = orig_path;
        }
        has_tracked_fds_.store(true, std::memory_order_release);
    } catch (...) {
        // Best-effort tracking under OOM.
    }
}

ProcVirtualizer& GetProcVirtualizer() noexcept {
    static ProcVirtualizer instance;
    return instance;
}

}  // namespace modlab::nativeio
