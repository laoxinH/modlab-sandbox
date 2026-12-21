#pragma once

#include <cstddef>
#include <cstdint>

namespace modlab::nativeio {

/** Shared numeric kind values matching both ProcFileKind and SeccompProcKind. */
enum class SharedProcKind : std::uint8_t {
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

struct ProcVfdEntry {
    std::uint8_t kind = 0;
    int tid = 0;
};

/**
 * Extracts the task TID associated with an opened /proc path:
 * - "/proc/thread-self/..." -> [current_tid]
 * - "/proc/{self,<pid>}/task/<tid>/..." -> <tid>
 * - "/proc/{self,<pid>}/<leaf>" -> 0 (process-level)
 */
int ExtractProcOpenTid(const char* orig_path, int current_tid) noexcept;

/** Lock-free, async-signal-safe tracking of a virtualized /proc fd shared by PLT and seccomp. */
void TrackSharedProcVfd(int fd, std::uint8_t kind, int tid) noexcept;

/** Lock-free, async-signal-safe lookup of (kind, tid) for a tracked virtual /proc fd. */
bool LookupSharedProcVfd(int fd, ProcVfdEntry& out) noexcept;

/** Lock-free, async-signal-safe removal when an fd is closed or reused for a non-virtual file. */
void RemoveSharedProcVfd(int fd) noexcept;

/** Lock-free reset of all tracked virtual /proc fds (called on ProcVirtualizer::Clear). */
void ClearSharedProcVfds() noexcept;

/** Formats "/proc/<pid>/task/<tid>/<leaf>" when tid > 0, else "/proc/<pid>/<leaf>". */
bool FormatProcVfdCanonicalPath(
    int self_pid,
    std::uint8_t kind,
    int tid,
    char* out,
    std::size_t out_cap,
    std::size_t& out_len) noexcept;

/**
 * Normalizes pure-anonymous (inode == 0) truncated ART reservation lines in /proc/<pid>/maps
 * (e.g. "[anon:dalvik-ElfFile reservation ...view-.../oat/arm64/base.odex]" -> "[anon:dalvik-ElfFile reservation]")
 * without dropping the VMA line. Returns rewritten byte count (> 0), or 0 if line is unchanged.
 */
std::size_t NormalizeTruncatedAnonMapsLine(
    const char* line,
    std::size_t len,
    char* out,
    std::size_t out_cap) noexcept;

/**
 * Rewrites a host ART/DEX/code_cache /proc/<pid>/maps (or smaps header) line into a standard
 * unnamed anonymous VMA ("<start>-<end> <perms> 00000000 00:00 0") instead of deleting it,
 * preventing memory-map holes while hiding host-only artifacts.
 */
std::size_t AnonymizeMapsHeaderLine(
    const char* line,
    std::size_t len,
    char* out,
    std::size_t out_cap) noexcept;

/**
 * Rewrites isolatedProcess SELinux context prefix "u:r:untrusted_app*:" to "u:r:isolated_app:"
 * while preserving the exact ":s0:..." tail and trailing NUL/newline.
 * Returns rewritten byte count (> 0), or 0 if unchanged.
 */
std::size_t RewriteIsolatedAttrContext(
    const char* raw,
    std::size_t len,
    char* out,
    std::size_t out_cap) noexcept;

}  // namespace modlab::nativeio
