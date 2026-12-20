#include "seccomp_snapshot.h"

#include "seccomp_raw_syscall.h"

#include <atomic>
#include <cerrno>
#include <cstring>
#include <fcntl.h>
#include <sys/syscall.h>
#include <unistd.h>

#ifndef MFD_CLOEXEC
#define MFD_CLOEXEC 0x0001U
#endif

namespace modlab::nativeio {

namespace {

constexpr const char* kSeccompMemfdLabel = "dalvik-jit-code-cache";
constexpr std::size_t kVirtualFdTableSize = 64;

std::atomic<std::uint64_t> g_seccomp_vfds[kVirtualFdTableSize] = {};
std::atomic<std::uint64_t> g_seccomp_temp_seq{0};

std::uint64_t PackVfd(int fd, SeccompProcKind kind) noexcept {
    return (static_cast<std::uint64_t>(static_cast<std::uint32_t>(fd)) << 8U) |
        static_cast<std::uint64_t>(static_cast<std::uint8_t>(kind));
}

void TrackSeccompVfd(int fd, SeccompProcKind kind) noexcept {
    if (fd < 0 || kind == SeccompProcKind::kNone) return;
    const std::uint64_t packed = PackVfd(fd, kind);
    const std::size_t start = static_cast<std::size_t>(fd) % kVirtualFdTableSize;
    for (std::size_t step = 0; step < kVirtualFdTableSize; ++step) {
        const std::size_t idx = (start + step) % kVirtualFdTableSize;
        std::uint64_t cur = g_seccomp_vfds[idx].load(std::memory_order_relaxed);
        if (cur == 0 || static_cast<int>(cur >> 8U) == fd) {
            if (g_seccomp_vfds[idx].compare_exchange_strong(cur, packed, std::memory_order_release)) return;
        }
    }
    g_seccomp_vfds[start].store(packed, std::memory_order_release);
}

SeccompProcKind LookupSeccompVfd(int fd) noexcept {
    if (fd < 0) return SeccompProcKind::kNone;
    for (std::size_t i = 0; i < kVirtualFdTableSize; ++i) {
        const std::uint64_t val = g_seccomp_vfds[i].load(std::memory_order_acquire);
        if (val != 0 && static_cast<int>(val >> 8U) == fd) return static_cast<SeccompProcKind>(val & 0xFFU);
    }
    return SeccompProcKind::kNone;
}

const char* LeafPathForKind(SeccompProcKind kind, std::size_t& out_len) noexcept {
    switch (kind) {
        case SeccompProcKind::kMaps: out_len = 4; return "maps";
        case SeccompProcKind::kSmaps: out_len = 5; return "smaps";
        case SeccompProcKind::kMountInfo: out_len = 9; return "mountinfo";
        case SeccompProcKind::kMounts: out_len = 6; return "mounts";
        case SeccompProcKind::kStatus: out_len = 6; return "status";
        case SeccompProcKind::kCmdline: out_len = 7; return "cmdline";
        default: out_len = 0; return "";
    }
}

std::size_t AppendDec(char* dst, std::size_t cap, std::uint64_t val) noexcept;

bool BuildCanonicalPathForPid(
    int self_pid, SeccompProcKind kind, char* out, std::size_t out_cap, std::size_t& out_len) noexcept {
    if (out == nullptr || out_cap < 32) return false;
    std::size_t leaf_len = 0;
    const char* leaf = LeafPathForKind(kind, leaf_len);
    if (leaf_len == 0) return false;
    const int pid = self_pid > 0 ? self_pid
        : static_cast<int>(modlab_raw_syscall6(SYS_getpid, 0, 0, 0, 0, 0, 0));
    std::memcpy(out, "/proc/", 6);
    std::size_t pos = 6;
    pos += AppendDec(out + pos, out_cap - pos - 2, static_cast<std::uint64_t>(pid > 0 ? pid : 0));
    out[pos++] = '/';
    if (pos + leaf_len >= out_cap) return false;
    std::memcpy(out + pos, leaf, leaf_len);
    out_len = pos + leaf_len;
    return true;
}

bool WriteAllSyscall(int fd, const char* data, std::size_t len) noexcept {
    std::size_t off = 0;
    while (off < len) {
        const long n = modlab_raw_syscall6(
            SYS_write, fd, reinterpret_cast<long>(data + off), static_cast<long>(len - off), 0, 0, 0);
        if (n == -EINTR) continue;
        if (n <= 0) return false;
        off += static_cast<std::size_t>(n);
    }
    return true;
}

std::size_t AppendDec(char* dst, std::size_t cap, std::uint64_t val) noexcept {
    char tmp[24];
    std::size_t n = 0;
    if (val == 0) tmp[n++] = '0';
    else while (val > 0 && n < sizeof(tmp)) { tmp[n++] = static_cast<char>('0' + (val % 10U)); val /= 10U; }
    const std::size_t c = n < cap ? n : cap;
    for (std::size_t i = 0; i < c; ++i) dst[i] = tmp[n - 1U - i];
    return c;
}

int CreateAsyncVirtualFd(const SeccompFlatSnapshot& snap) noexcept {
    int vfd = static_cast<int>(modlab_raw_syscall6(
        SYS_memfd_create, reinterpret_cast<long>(kSeccompMemfdLabel), MFD_CLOEXEC, 0, 0, 0, 0));
    if (vfd >= 0) return vfd;
    if (snap.temp_fallback_dir.len == 0) return -1;
    char path[320];
    if (snap.temp_fallback_dir.len + 40 >= sizeof(path)) return -1;
    std::memcpy(path, snap.temp_fallback_dir.data, snap.temp_fallback_dir.len);
    std::size_t pos = snap.temp_fallback_dir.len;
    std::memcpy(path + pos, "/.ml_sc_", 8);
    pos += 8;
    pos += AppendDec(path + pos, sizeof(path) - pos - 24, static_cast<std::uint64_t>(snap.self_pid > 0 ? snap.self_pid : 0));
    path[pos++] = '_';
    pos += AppendDec(path + pos, sizeof(path) - pos - 1, g_seccomp_temp_seq.fetch_add(1, std::memory_order_relaxed));
    path[pos] = '\0';
    vfd = static_cast<int>(modlab_raw_syscall6(
        SYS_openat, AT_FDCWD, reinterpret_cast<long>(path), O_RDWR | O_CREAT | O_EXCL | O_CLOEXEC, 0600, 0, 0));
    if (vfd >= 0) modlab_raw_syscall6(SYS_unlinkat, AT_FDCWD, reinterpret_cast<long>(path), 0, 0, 0, 0);
    return vfd;
}

const char* FindSubstr(const char* hay, std::size_t hay_len, const char* needle, std::size_t needle_len) noexcept {
    if (needle_len == 0 || hay_len < needle_len) return nullptr;
    const std::size_t limit = hay_len - needle_len;
    for (std::size_t i = 0; i <= limit; ++i) {
        if (hay[i] == needle[0] && std::memcmp(hay + i, needle, needle_len) == 0) return hay + i;
    }
    return nullptr;
}

bool LineHasHideToken(const char* line, std::size_t len, const SeccompFlatSnapshot& snap) noexcept {
    for (std::uint16_t i = 0; i < snap.hide_token_count; ++i) {
        const auto& tok = snap.hide_tokens[i];
        if (tok.len > 0 && FindSubstr(line, len, tok.data, tok.len) != nullptr) return true;
    }
    return false;
}

bool IsHostArtOrDexArtifactAsyncSafe(const char* text, std::size_t len, const SeccompFlatSnapshot& snap) noexcept {
    if (len == 0 || !LineHasHideToken(text, len, snap)) return false;
    if (FindSubstr(text, len, "/modlab_sandbox/users/", 22) != nullptr) return false;
    return FindSubstr(text, len, "/oat_primary/", 13) != nullptr ||
        FindSubstr(text, len, "/oat/", 5) != nullptr ||
        FindSubstr(text, len, "/code_cache/", 12) != nullptr ||
        FindSubstr(text, len, ".odex", 5) != nullptr ||
        FindSubstr(text, len, ".vdex", 5) != nullptr ||
        FindSubstr(text, len, ".art", 4) != nullptr ||
        FindSubstr(text, len, ".dex", 4) != nullptr;
}

bool IsSmapsHeader(const char* line, std::size_t len) noexcept {
    if (len == 0) return false;
    const char c = line[0];
    if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) return false;
    for (std::size_t i = 1; i < len; ++i) {
        if (line[i] == '-') return true;
        if (line[i] == ' ') return false;
    }
    return false;
}

std::size_t ApplyLineRewrites(
    const char* line, std::size_t len, const SeccompFlatSnapshot& snap, char* out, std::size_t out_cap) noexcept {
    std::size_t cur_len = len < out_cap ? len : out_cap;
    std::memcpy(out, line, cur_len);
    if (snap.path_rewrite_count == 0) return cur_len;
    char scratch[2048];
    for (std::uint16_t i = 0; i < snap.path_rewrite_count; ++i) {
        const auto& rw = snap.path_rewrites[i];
        if (rw.src.len == 0) continue;
        std::size_t src_pos = 0, dst_pos = 0;
        bool changed = false;
        while (src_pos < cur_len) {
            const char* hit = FindSubstr(out + src_pos, cur_len - src_pos, rw.src.data, rw.src.len);
            if (hit == nullptr) {
                const std::size_t rem = cur_len - src_pos;
                if (dst_pos + rem > sizeof(scratch)) break;
                std::memcpy(scratch + dst_pos, out + src_pos, rem);
                dst_pos += rem;
                break;
            }
            changed = true;
            const std::size_t before = static_cast<std::size_t>(hit - (out + src_pos));
            if (dst_pos + before + rw.dst.len > sizeof(scratch)) { changed = false; break; }
            if (before > 0) { std::memcpy(scratch + dst_pos, out + src_pos, before); dst_pos += before; }
            if (rw.dst.len > 0) { std::memcpy(scratch + dst_pos, rw.dst.data, rw.dst.len); dst_pos += rw.dst.len; }
            src_pos += before + rw.src.len;
        }
        if (changed && dst_pos <= out_cap) { std::memcpy(out, scratch, dst_pos); cur_len = dst_pos; }
    }
    return cur_len;
}

bool ProcessProcLine(
    int vfd, const char* line, std::size_t len, bool has_nl,
    SeccompProcKind kind, const SeccompFlatSnapshot& snap, bool& skip_smaps_block) noexcept {
    if (kind == SeccompProcKind::kStatus) {
        if (snap.process_short_name_len > 0 && len >= 6 && std::memcmp(line, "Name:\t", 6) == 0) {
            if (!WriteAllSyscall(vfd, "Name:\t", 6) ||
                !WriteAllSyscall(vfd, snap.process_short_name, snap.process_short_name_len)) return false;
        } else if (snap.isolated_uid > 0 && len >= 5 && std::memcmp(line, "Uid:\t", 5) == 0) {
            char ubuf[64];
            std::memcpy(ubuf, "Uid:", 4);
            std::size_t up = 4;
            for (int k = 0; k < 4; ++k) {
                ubuf[up++] = '\t';
                up += AppendDec(ubuf + up, sizeof(ubuf) - up, static_cast<std::uint64_t>(snap.isolated_uid));
            }
            if (!WriteAllSyscall(vfd, ubuf, up)) return false;
        } else if (len >= 11 && std::memcmp(line, "NoNewPrivs:", 11) == 0) {
            if (!WriteAllSyscall(vfd, "NoNewPrivs:\t1", 13)) return false;
        } else if (len >= 16 && std::memcmp(line, "Seccomp_filters:", 16) == 0) {
            if (!WriteAllSyscall(vfd, "Seccomp_filters:\t1", 18)) return false;
        } else if (!WriteAllSyscall(vfd, line, len)) return false;
        return !has_nl || WriteAllSyscall(vfd, "\n", 1);
    }
    if (kind == SeccompProcKind::kSmaps && !IsSmapsHeader(line, len)) {
        return skip_smaps_block || (WriteAllSyscall(vfd, line, len) && (!has_nl || WriteAllSyscall(vfd, "\n", 1)));
    }
    const bool is_maps = (kind == SeccompProcKind::kMaps || kind == SeccompProcKind::kSmaps);
    if (is_maps && IsHostArtOrDexArtifactAsyncSafe(line, len, snap)) {
        if (kind == SeccompProcKind::kSmaps) skip_smaps_block = true;
        return true;
    }
    char rewritten[2048];
    const std::size_t rw_len = (is_maps || kind == SeccompProcKind::kMountInfo || kind == SeccompProcKind::kMounts)
        ? ApplyLineRewrites(line, len, snap, rewritten, sizeof(rewritten))
        : (len < sizeof(rewritten) ? (std::memcpy(rewritten, line, len), len) : sizeof(rewritten));
    const bool drop = LineHasHideToken(rewritten, rw_len, snap);
    if (kind == SeccompProcKind::kSmaps) skip_smaps_block = drop;
    if (drop) return true;
    return WriteAllSyscall(vfd, rewritten, rw_len) && (!has_nl || WriteAllSyscall(vfd, "\n", 1));
}

const char* StripProcSelfPrefix(const char* orig_path, int self_pid) noexcept {
    if (orig_path == nullptr || std::memcmp(orig_path, "/proc/", 6) != 0) return nullptr;
    const char* p = orig_path + 6;
    if (std::memcmp(p, "self/", 5) == 0) p += 5;
    else if (std::memcmp(p, "thread-self/", 12) == 0) p += 12;
    else {
        const char* slash = std::strchr(p, '/');
        if (slash == nullptr || slash == p) return nullptr;
        int pid = 0;
        for (const char* q = p; q < slash; ++q) {
            if (*q < '0' || *q > '9') return nullptr;
            pid = pid * 10 + (*q - '0');
        }
        if (pid != self_pid) return nullptr;
        p = slash + 1;
    }
    if (std::memcmp(p, "task/", 5) == 0) {
        const char* tid_slash = std::strchr(p + 5, '/');
        if (tid_slash == nullptr || tid_slash == p + 5) return nullptr;
        for (const char* q = p + 5; q < tid_slash; ++q) if (*q < '0' || *q > '9') return nullptr;
        p = tid_slash + 1;
    }
    return p;
}
bool ParseProcFdTarget(const char* orig_path, int self_pid, int& out_fd) noexcept {
    const char* p = StripProcSelfPrefix(orig_path, self_pid);
    if (p == nullptr || std::memcmp(p, "fd/", 3) != 0 || p[3] == '\0') return false;
    int fd = 0;
    for (p += 3; *p != '\0'; ++p) {
        if (*p < '0' || *p > '9') return false;
        fd = fd * 10 + (*p - '0');
    }
    out_fd = fd;
    return true;
}
bool IsProcMapFilesTarget(const char* orig_path, int self_pid) noexcept {
    const char* p = StripProcSelfPrefix(orig_path, self_pid);
    return p != nullptr && std::memcmp(p, "map_files/", 10) == 0 && p[10] != '\0';
}

long TryApplyFlatRewrites(
    const FlatPairEntry* entries, std::uint16_t count, char* buf, std::size_t bufsiz, std::size_t ulen, long orig_len) noexcept {
    for (std::uint16_t i = 0; i < count; ++i) {
        const auto& rw = entries[i];
        if (rw.src.len == 0 || ulen < rw.src.len || std::memcmp(buf, rw.src.data, rw.src.len) != 0) continue;
        if (ulen > rw.src.len && rw.src.data[rw.src.len - 1] != '/' && buf[rw.src.len] != '/') continue;
        const std::size_t suffix_len = ulen - rw.src.len;
        char tmp[1024];
        if (static_cast<std::size_t>(rw.dst.len) + suffix_len > sizeof(tmp)) return orig_len;
        std::memcpy(tmp, rw.dst.data, rw.dst.len);
        if (suffix_len > 0) std::memcpy(tmp + rw.dst.len, buf + rw.src.len, suffix_len);
        const std::size_t total = static_cast<std::size_t>(rw.dst.len) + suffix_len;
        const std::size_t copy_n = total < bufsiz ? total : bufsiz;
        std::memcpy(buf, tmp, copy_n);
        if (copy_n < ulen) std::memset(buf + copy_n, 0, ulen - copy_n);
        return static_cast<long>(copy_n);
    }
    return -1;
}

}  // namespace

void OnSeccompVirtualFdClosed(int fd) noexcept {
    if (fd < 0) return;
    for (std::size_t i = 0; i < kVirtualFdTableSize; ++i) {
        std::uint64_t val = g_seccomp_vfds[i].load(std::memory_order_relaxed);
        if (val != 0 && static_cast<int>(val >> 8U) == fd) {
            g_seccomp_vfds[i].compare_exchange_strong(val, 0, std::memory_order_release);
        }
    }
}

SeccompProcKind LookupSeccompVirtualFd(int fd) noexcept { return LookupSeccompVfd(fd); }

int VirtualizeProcFdAsyncSafe(const SeccompFlatSnapshot& snap, int real_fd, SeccompProcKind kind) noexcept {
    if (kind == SeccompProcKind::kNone) return real_fd;
    const int vfd = CreateAsyncVirtualFd(snap);
    if (vfd < 0) return real_fd;
    if (kind == SeccompProcKind::kCmdline) {
        const char* cmd = snap.guest_cmdline_len > 0 ? snap.guest_cmdline : snap.process_short_name;
        const std::size_t clen = snap.guest_cmdline_len > 0 ? snap.guest_cmdline_len : snap.process_short_name_len;
        const bool ok = (clen == 0 || WriteAllSyscall(vfd, cmd, clen)) &&
            WriteAllSyscall(vfd, "\0", 1) && modlab_raw_syscall6(SYS_lseek, vfd, 0, SEEK_SET, 0, 0, 0) == 0;
        if (!ok) { modlab_raw_syscall6(SYS_close, vfd, 0, 0, 0, 0, 0); return real_fd; }
        if (real_fd >= 0) modlab_raw_syscall6(SYS_close, real_fd, 0, 0, 0, 0, 0);
        TrackSeccompVfd(vfd, kind);
        return vfd;
    }
    if (real_fd < 0) { modlab_raw_syscall6(SYS_close, vfd, 0, 0, 0, 0, 0); return real_fd; }

    char read_buf[4096], line_buf[2048];
    std::size_t line_len = 0;
    bool skip_smaps_block = false, write_ok = true;
    while (write_ok) {
        const long n = modlab_raw_syscall6(
            SYS_read, real_fd, reinterpret_cast<long>(read_buf), static_cast<long>(sizeof(read_buf)), 0, 0, 0);
        if (n == -EINTR) continue;
        if (n <= 0) break;
        for (long i = 0; i < n && write_ok; ++i) {
            if (read_buf[i] == '\n') {
                write_ok = ProcessProcLine(vfd, line_buf, line_len, true, kind, snap, skip_smaps_block);
                line_len = 0;
            } else if (line_len < sizeof(line_buf)) {
                line_buf[line_len++] = read_buf[i];
            }
        }
    }
    if (write_ok && line_len > 0) {
        write_ok = ProcessProcLine(vfd, line_buf, line_len, false, kind, snap, skip_smaps_block);
    }
    if (write_ok && modlab_raw_syscall6(SYS_lseek, vfd, 0, SEEK_SET, 0, 0, 0) == 0) {
        modlab_raw_syscall6(SYS_close, real_fd, 0, 0, 0, 0, 0);
        TrackSeccompVfd(vfd, kind);
        return vfd;
    }
    modlab_raw_syscall6(SYS_close, vfd, 0, 0, 0, 0, 0);
    modlab_raw_syscall6(SYS_lseek, real_fd, 0, SEEK_SET, 0, 0, 0);
    return real_fd;
}

long RewriteReadlinkAsyncSafe(
    const SeccompFlatSnapshot& snap, int /*dirfd*/, const char* orig_path,
    char* buf, std::size_t bufsiz, long orig_len) noexcept {
    if (!snap.proc_stealth_enabled || orig_len <= 0 || buf == nullptr || bufsiz == 0) return orig_len;
    const std::size_t ulen = static_cast<std::size_t>(orig_len);
    int qfd = -1;
    if (ParseProcFdTarget(orig_path, snap.self_pid, qfd)) {
        const bool is_memfd = ulen >= 7 && std::memcmp(buf, "/memfd:", 7) == 0;
        const bool is_tmp = snap.temp_fallback_dir.len > 0 && ulen >= snap.temp_fallback_dir.len &&
            std::memcmp(buf, snap.temp_fallback_dir.data, snap.temp_fallback_dir.len) == 0;
        if (is_memfd || is_tmp) {
            const SeccompProcKind kind = LookupSeccompVfd(qfd);
            if (kind != SeccompProcKind::kNone) {
                char canonical_buf[160];
                std::size_t clen = 0;
                if (BuildCanonicalPathForPid(snap.self_pid, kind, canonical_buf, sizeof(canonical_buf), clen)) {
                    const std::size_t copy_n = clen < bufsiz ? clen : bufsiz;
                    std::memcpy(buf, canonical_buf, copy_n);
                    if (copy_n < ulen) std::memset(buf + copy_n, 0, ulen - copy_n);
                    return static_cast<long>(copy_n);
                }
            }
        } else {
            OnSeccompVirtualFdClosed(qfd);
        }
    }
    const bool is_host_art = IsHostArtOrDexArtifactAsyncSafe(buf, ulen, snap);
    if (is_host_art) return orig_len;
    if (IsProcMapFilesTarget(orig_path, snap.self_pid)) {
        const long map_rc = TryApplyFlatRewrites(snap.path_rewrites, snap.path_rewrite_count, buf, bufsiz, ulen, orig_len);
        if (map_rc >= 0) return map_rc;
    }
    const long rl_rc = TryApplyFlatRewrites(snap.readlink_rewrites, snap.readlink_rewrite_count, buf, bufsiz, ulen, orig_len);
    return rl_rc >= 0 ? rl_rc : orig_len;
}

}  // namespace modlab::nativeio
