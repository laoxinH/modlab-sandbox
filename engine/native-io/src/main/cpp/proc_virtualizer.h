#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <memory>
#include <string>
#include <string_view>
#include <sys/types.h>
#include <utility>
#include <vector>

namespace modlab::nativeio {

enum class ProcFileKind {
    kNone = 0,
    kMaps,
    kSmaps,
    kMountInfo,
    kStatus,
    kCmdline,
    kMounts,
};

struct ProcLineIdentityRewrite {
    std::string source_path;
    std::string target_path;
};

struct ProcStealthSnapshot {
    std::vector<std::string> hide_tokens;
    std::vector<std::pair<std::string, std::string>> path_rewrites;
    std::vector<std::pair<std::string, std::string>> reverse_readlink_rewrites;
    std::vector<ProcLineIdentityRewrite> line_identity_rewrites;
    std::string process_short_name;
    std::string process_cmdline;
    std::string temp_fallback_dir;
};

/**
 * Virtualizes /proc/self/{maps,smaps,mountinfo,status} (and /proc/<pid>/...) via memfd
 * with unlinked temp-file fallback, and provides Double-Guard readlink fd spoofing plus
 * reverse path desanitization for redirected sandbox files.
 *
 * Disabled by default (stealth_enabled = false) with near-zero fast-path overhead.
 */
class ProcVirtualizer final {
public:
    ProcVirtualizer() noexcept;
    ProcVirtualizer(const ProcVirtualizer&) = delete;
    ProcVirtualizer& operator=(const ProcVirtualizer&) = delete;

    int Configure(ProcStealthSnapshot config) noexcept;
    void Clear() noexcept;
    int SetProcessShortName(std::string_view name) noexcept;
    int SetProcessDumpable(bool dumpable) noexcept;

    bool IsEnabled() const noexcept;
    bool MatchProcFile(const char* path, ProcFileKind& out_kind) const noexcept;

    int VirtualizeOpenedFd(int real_fd, ProcFileKind kind, const char* orig_path = nullptr) noexcept;
    FILE* VirtualizeOpenedFile(FILE* real_fp, ProcFileKind kind, const char* mode, const char* orig_path = nullptr) noexcept;

    void OnFdClosed(int fd) noexcept;
    ssize_t RewriteReadlinkResult(const char* orig_path, char* buf, std::size_t bufsiz, ssize_t orig_len) noexcept;
    std::shared_ptr<const ProcStealthSnapshot> LoadSnapshot() const noexcept;

private:
    static constexpr std::size_t kVirtualFdSlots = 128;

    int CreateVirtualFdWithContent(std::string_view content, const ProcStealthSnapshot& snap) noexcept;
    void TrackVirtualFd(int fd, ProcFileKind kind, const char* orig_path) noexcept;
    ProcFileKind LookupVirtualFd(int fd) const noexcept;

    std::shared_ptr<const ProcStealthSnapshot> snapshot_;
    std::atomic<bool> stealth_enabled_{false};
    std::atomic<std::uint64_t> virtual_fds_[kVirtualFdSlots]{};
    std::atomic<std::uint32_t> tracked_fd_count_{0};
    std::atomic<std::uint64_t> temp_seq_{0};
};

ProcVirtualizer& GetProcVirtualizer() noexcept;

}  // namespace modlab::nativeio
