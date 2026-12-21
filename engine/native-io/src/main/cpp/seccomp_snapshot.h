#pragma once

#include <cstddef>
#include <cstdint>
#include <string_view>

namespace modlab::nativeio {

enum class SeccompProcKind : std::uint8_t {
    kNone = 0,
    kMaps = 1,
    kSmaps = 2,
    kMountInfo = 3,
    kStatus = 4,
    kCmdline = 5,
    kMounts = 6,
    kAttrCurrent = 7,
    kAttrPrev = 8,
};

struct FlatPathStr {
    static constexpr std::size_t kCap = 256;
    char data[kCap] = {};
    std::uint16_t len = 0;
};

struct FlatTokenStr {
    static constexpr std::size_t kCap = 128;
    char data[kCap] = {};
    std::uint16_t len = 0;
};

struct FlatPairEntry {
    FlatPathStr src;
    FlatPathStr dst;
};

/**
 * Immutable, trivially-destructible, heap-free snapshot consumed directly inside
 * the async-signal-safe SIGSYS handler via atomic pointer load.
 */
struct SeccompFlatSnapshot {
    static constexpr std::size_t kMaxRules = 32;
    static constexpr std::size_t kMaxRoots = 24;
    static constexpr std::size_t kMaxExempts = 16;
    static constexpr std::size_t kMaxHideTokens = 24;
    static constexpr std::size_t kMaxRewrites = 16;
    static constexpr std::size_t kMaxDenyPrefixes = 16;

    bool path_redirect_enabled = false;
    std::uint16_t rule_count = 0;
    FlatPairEntry rules[kMaxRules];

    std::uint16_t protected_root_count = 0;
    FlatPathStr protected_roots[kMaxRoots];

    std::uint16_t exempt_count = 0;
    FlatPathStr exempt_prefixes[kMaxExempts];

    std::uint16_t isolated_deny_count = 0;
    FlatPathStr isolated_deny_prefixes[kMaxDenyPrefixes];

    bool proc_stealth_enabled = false;
    std::uint16_t hide_token_count = 0;
    FlatTokenStr hide_tokens[kMaxHideTokens];

    std::uint16_t path_rewrite_count = 0;
    FlatPairEntry path_rewrites[kMaxRewrites];

    std::uint16_t readlink_rewrite_count = 0;
    FlatPairEntry readlink_rewrites[kMaxRewrites];

    char process_short_name[32] = {};
    std::uint16_t process_short_name_len = 0;

    char guest_cmdline[128] = {};
    std::uint16_t guest_cmdline_len = 0;

    FlatPathStr temp_fallback_dir;
    std::int32_t self_pid = 0;
    std::int32_t isolated_uid = -1;
};

/** Publishes a new immutable flat snapshot from PathRedirector + ProcVirtualizer. */
const SeccompFlatSnapshot* PublishSeccompSnapshot(std::string_view guest_cmdline) noexcept;

/** Async-signal-safe atomic load of the currently published snapshot (may be nullptr). */
const SeccompFlatSnapshot* LoadSeccompSnapshotAsyncSafe() noexcept;

/**
 * Pure-stack, async-signal-safe path normalization + prefix redirection.
 * Returns true if redirected into [out_buf] (NUL-terminated); false if unchanged.
 */
bool RedirectPathAsyncSafe(
    const SeccompFlatSnapshot& snap,
    const char* raw_path,
    char* out_buf,
    std::size_t out_cap) noexcept;

bool IsIsolatedDeniedAsyncSafe(const SeccompFlatSnapshot& snap, const char* raw_path) noexcept;

/**
 * Pure-stack, async-signal-safe /proc target matcher.
 * Matches /proc/self/{maps,smaps,mountinfo,status,cmdline}, /proc/<pid>/...,
 * and relative leaves when dirfd resolves to /proc/<pid>.
 */
bool MatchProcPathAsyncSafe(
    const SeccompFlatSnapshot& snap,
    int dirfd,
    const char* raw_path,
    SeccompProcKind& out_kind) noexcept;

/**
 * Pure-stack, async-signal-safe /proc virtualization using modlab_raw_syscall6.
 * For kCmdline, synthesizes <guest_cmdline>\0 directly (real_fd may be -1).
 * For other kinds, streams & filters real_fd into a memfd (or unlinked temp file),
 * closes real_fd on success, tracks vfd atomically, and returns vfd (or real_fd on error).
 */
int VirtualizeProcFdAsyncSafe(
    const SeccompFlatSnapshot& snap,
    int real_fd,
    SeccompProcKind kind,
    const char* orig_path = nullptr) noexcept;

/**
 * Pure-stack, async-signal-safe readlinkat result desanitizer (Double-Guard /proc/self/fd
 * virtual memfd spoofing + reverse sandbox path rewriting).
 */
long RewriteReadlinkAsyncSafe(
    const SeccompFlatSnapshot& snap,
    int dirfd,
    const char* orig_path,
    char* buf,
    std::size_t bufsiz,
    long orig_len) noexcept;

/** Lock-free notification when a file descriptor is closed (prevents fd reuse spoofing). */
void OnSeccompVirtualFdClosed(int fd) noexcept;

/** Lock-free lookup of a virtual /proc fd created by the seccomp handler. */
SeccompProcKind LookupSeccompVirtualFd(int fd) noexcept;

}  // namespace modlab::nativeio
