#include "proc_vfd_table.h"

#include <atomic>
#include <cstring>

namespace modlab::nativeio {

namespace {

constexpr std::size_t kSharedVfdSlots = 128;
constexpr std::uint32_t kFdMask = 0x00FFFFFFU;

std::atomic<std::uint64_t> g_shared_vfds[kSharedVfdSlots]{};
std::atomic<std::uint32_t> g_shared_vfd_count{0};

std::uint64_t PackSharedVfd(int fd, std::uint8_t kind, int tid) noexcept {
    const std::uint64_t u_tid = tid > 0 ? static_cast<std::uint64_t>(static_cast<std::uint32_t>(tid)) : 0ULL;
    const std::uint64_t u_fd = static_cast<std::uint64_t>(static_cast<std::uint32_t>(fd) & kFdMask);
    return (u_tid << 32U) | (u_fd << 8U) | static_cast<std::uint64_t>(kind);
}

int UnpackFd(std::uint64_t packed) noexcept {
    return static_cast<int>((packed >> 8U) & kFdMask);
}

std::uint8_t UnpackKind(std::uint64_t packed) noexcept {
    return static_cast<std::uint8_t>(packed & 0xFFU);
}

int UnpackTid(std::uint64_t packed) noexcept {
    return static_cast<int>(static_cast<std::uint32_t>(packed >> 32U));
}

std::size_t AppendDec(char* dst, std::size_t cap, std::uint64_t val) noexcept {
    char tmp[24];
    std::size_t n = 0;
    if (val == 0) {
        tmp[n++] = '0';
    } else {
        while (val > 0 && n < sizeof(tmp)) {
            tmp[n++] = static_cast<char>('0' + (val % 10U));
            val /= 10U;
        }
    }
    const std::size_t c = n < cap ? n : cap;
    for (std::size_t i = 0; i < c; ++i) dst[i] = tmp[n - 1U - i];
    return c;
}

const char* LeafForKind(std::uint8_t kind, std::size_t& out_len) noexcept {
    switch (static_cast<SharedProcKind>(kind)) {
        case SharedProcKind::kMaps: out_len = 4; return "maps";
        case SharedProcKind::kSmaps: out_len = 5; return "smaps";
        case SharedProcKind::kMountInfo: out_len = 9; return "mountinfo";
        case SharedProcKind::kStatus: out_len = 6; return "status";
        case SharedProcKind::kCmdline: out_len = 7; return "cmdline";
        case SharedProcKind::kMounts: out_len = 6; return "mounts";
        case SharedProcKind::kAttrCurrent: out_len = 12; return "attr/current";
        case SharedProcKind::kAttrPrev: out_len = 9; return "attr/prev";
        case SharedProcKind::kNone:
        default: out_len = 0; return "";
    }
}

bool EndsWith(const char* s, std::size_t len, const char* suffix, std::size_t slen) noexcept {
    return len >= slen && std::memcmp(s + (len - slen), suffix, slen) == 0;
}

bool HasSubstr(const char* s, std::size_t len, const char* needle, std::size_t nlen) noexcept {
    if (nlen == 0 || len < nlen) return false;
    const std::size_t limit = len - nlen;
    for (std::size_t i = 0; i <= limit; ++i) {
        if (s[i] == needle[0] && std::memcmp(s + i, needle, nlen) == 0) return true;
    }
    return false;
}

}  // namespace

int ExtractProcOpenTid(const char* orig_path, int current_tid) noexcept {
    if (orig_path == nullptr || std::memcmp(orig_path, "/proc/", 6) != 0) return 0;
    const char* p = orig_path + 6;
    if (std::memcmp(p, "thread-self/", 12) == 0) {
        return current_tid > 0 ? current_tid : 0;
    }
    if (std::memcmp(p, "self/", 5) == 0) {
        p += 5;
    } else {
        const char* slash = std::strchr(p, '/');
        if (slash == nullptr || slash == p) return 0;
        for (const char* q = p; q < slash; ++q) {
            if (*q < '0' || *q > '9') return 0;
        }
        p = slash + 1;
    }
    if (std::memcmp(p, "task/", 5) != 0) return 0;
    const char* tid_start = p + 5;
    const char* tid_slash = std::strchr(tid_start, '/');
    if (tid_slash == nullptr || tid_slash == tid_start) return 0;
    std::uint64_t tid = 0;
    for (const char* q = tid_start; q < tid_slash; ++q) {
        if (*q < '0' || *q > '9') return 0;
        tid = tid * 10U + static_cast<std::uint64_t>(*q - '0');
        if (tid > 0x7FFFFFFFU) return 0;
    }
    return static_cast<int>(tid);
}

void TrackSharedProcVfd(int fd, std::uint8_t kind, int tid) noexcept {
    if (fd < 0 || kind == 0 || static_cast<std::uint32_t>(fd) > kFdMask) return;
    const std::uint64_t packed = PackSharedVfd(fd, kind, tid);
    const std::size_t start = static_cast<std::size_t>(fd) % kSharedVfdSlots;
    for (std::size_t step = 0; step < kSharedVfdSlots; ++step) {
        const std::size_t idx = (start + step) % kSharedVfdSlots;
        std::uint64_t cur = g_shared_vfds[idx].load(std::memory_order_relaxed);
        if (cur == 0 || UnpackFd(cur) == fd) {
            if (g_shared_vfds[idx].compare_exchange_strong(cur, packed, std::memory_order_release)) {
                if (cur == 0) g_shared_vfd_count.fetch_add(1, std::memory_order_release);
                return;
            }
        }
    }
    const std::uint64_t prev = g_shared_vfds[start].exchange(packed, std::memory_order_release);
    if (prev == 0) g_shared_vfd_count.fetch_add(1, std::memory_order_release);
}

bool LookupSharedProcVfd(int fd, ProcVfdEntry& out) noexcept {
    out = ProcVfdEntry{};
    if (fd < 0 || g_shared_vfd_count.load(std::memory_order_acquire) == 0) return false;
    const std::size_t start = static_cast<std::size_t>(fd) % kSharedVfdSlots;
    for (std::size_t step = 0; step < kSharedVfdSlots; ++step) {
        const std::size_t idx = (start + step) % kSharedVfdSlots;
        const std::uint64_t val = g_shared_vfds[idx].load(std::memory_order_acquire);
        if (val != 0 && UnpackFd(val) == fd) {
            out.kind = UnpackKind(val);
            out.tid = UnpackTid(val);
            return out.kind != 0;
        }
    }
    return false;
}

void RemoveSharedProcVfd(int fd) noexcept {
    if (fd < 0 || g_shared_vfd_count.load(std::memory_order_acquire) == 0) return;
    for (std::size_t i = 0; i < kSharedVfdSlots; ++i) {
        std::uint64_t val = g_shared_vfds[i].load(std::memory_order_relaxed);
        if (val != 0 && UnpackFd(val) == fd) {
            if (g_shared_vfds[i].compare_exchange_strong(val, 0, std::memory_order_release)) {
                const std::uint32_t prev = g_shared_vfd_count.load(std::memory_order_relaxed);
                if (prev > 0) g_shared_vfd_count.fetch_sub(1, std::memory_order_release);
            }
        }
    }
}

void ClearSharedProcVfds() noexcept {
    for (std::size_t i = 0; i < kSharedVfdSlots; ++i) {
        g_shared_vfds[i].store(0, std::memory_order_release);
    }
    g_shared_vfd_count.store(0, std::memory_order_release);
}

bool FormatProcVfdCanonicalPath(
    int self_pid, std::uint8_t kind, int tid, char* out, std::size_t out_cap, std::size_t& out_len) noexcept {
    out_len = 0;
    if (out == nullptr || out_cap < 48 || self_pid <= 0) return false;
    std::size_t leaf_len = 0;
    const char* leaf = LeafForKind(kind, leaf_len);
    if (leaf_len == 0) return false;
    std::memcpy(out, "/proc/", 6);
    std::size_t pos = 6;
    pos += AppendDec(out + pos, out_cap - pos - 2, static_cast<std::uint64_t>(self_pid));
    out[pos++] = '/';
    if (tid > 0) {
        if (pos + 24 + leaf_len >= out_cap) return false;
        std::memcpy(out + pos, "task/", 5);
        pos += 5;
        pos += AppendDec(out + pos, out_cap - pos - 2, static_cast<std::uint64_t>(tid));
        out[pos++] = '/';
    }
    if (pos + leaf_len >= out_cap) return false;
    std::memcpy(out + pos, leaf, leaf_len);
    out[pos + leaf_len] = '\0';
    out_len = pos + leaf_len;
    return true;
}

std::size_t NormalizeTruncatedAnonMapsLine(
    const char* line, std::size_t len, char* out, std::size_t out_cap) noexcept {
    if (line == nullptr || len < 32 || out == nullptr) return 0;
    // Parse 5 fields: addr perms offset dev inode [whitespace] pathname
    std::size_t i = 0;
    const char* inode_ptr = nullptr;
    std::size_t inode_len = 0;
    for (int field = 0; field < 5; ++field) {
        while (i < len && (line[i] == ' ' || line[i] == '\t')) ++i;
        const std::size_t start = i;
        while (i < len && line[i] != ' ' && line[i] != '\t') ++i;
        if (start == i) return 0;
        if (field == 4) {
            inode_ptr = line + start;
            inode_len = i - start;
        }
    }
    if (inode_len != 1 || inode_ptr[0] != '0') return 0;
    while (i < len && (line[i] == ' ' || line[i] == '\t')) ++i;
    if (i >= len) return 0;

    const char* path = line + i;
    const std::size_t path_len = len - i;
    constexpr const char* kElfResPrefix = "[anon:dalvik-ElfFile reservation";
    constexpr std::size_t kElfResPrefixLen = 32;
    constexpr const char* kZeroSegPrefix = "[anon:dalvik-Zero-initialized";
    constexpr std::size_t kZeroSegPrefixLen = 29;

    const char* replacement = nullptr;
    std::size_t repl_len = 0;
    if (path_len > kElfResPrefixLen + 1 && std::memcmp(path, kElfResPrefix, kElfResPrefixLen) == 0) {
        replacement = "[anon:dalvik-ElfFile reservation]";
        repl_len = 33;
    } else if (path_len > kZeroSegPrefixLen + 1 && std::memcmp(path, kZeroSegPrefix, kZeroSegPrefixLen) == 0) {
        replacement = "[anon:dalvik-Zero-initialized]";
        repl_len = 30;
    } else {
        return 0;
    }
    const bool has_truncated_artifact =
        EndsWith(path, path_len, ".odex]", 6) ||
        EndsWith(path, path_len, ".vdex]", 6) ||
        EndsWith(path, path_len, ".art]", 5) ||
        (EndsWith(path, path_len, "]", 1) && HasSubstr(path, path_len, "...", 3));
    if (!has_truncated_artifact) return 0;
    if (i + repl_len > out_cap) return 0;
    std::memcpy(out, line, i);
    std::memcpy(out + i, replacement, repl_len);
    return i + repl_len;
}

std::size_t AnonymizeMapsHeaderLine(
    const char* line, std::size_t len, char* out, std::size_t out_cap) noexcept {
    if (line == nullptr || len < 10 || out == nullptr) return 0;
    std::size_t i = 0;
    while (i < len && line[i] != ' ' && line[i] != '\t') ++i;
    const std::size_t addr_len = i;
    if (addr_len < 3) return 0;
    while (i < len && (line[i] == ' ' || line[i] == '\t')) ++i;
    const std::size_t perm_start = i;
    while (i < len && line[i] != ' ' && line[i] != '\t') ++i;
    const std::size_t perm_len = i - perm_start;
    if (perm_len != 4) return 0;
    constexpr const char* kAnonTail = " 00000000 00:00 0";
    constexpr std::size_t kAnonTailLen = 17;
    const std::size_t total = addr_len + 1 + perm_len + kAnonTailLen;
    if (total > out_cap) return 0;
    std::memcpy(out, line, addr_len);
    out[addr_len] = ' ';
    std::memcpy(out + addr_len + 1, line + perm_start, perm_len);
    std::memcpy(out + addr_len + 1 + perm_len, kAnonTail, kAnonTailLen);
    return total;
}

std::size_t RewriteIsolatedAttrContext(
    const char* raw, std::size_t len, char* out, std::size_t out_cap) noexcept {
    constexpr const char* kMatchPrefix = "u:r:untrusted_app";
    constexpr std::size_t kMatchPrefixLen = 17;
    constexpr const char* kIsoPrefix = "u:r:isolated_app";
    constexpr std::size_t kIsoPrefixLen = 16;
    if (raw == nullptr || out == nullptr || len <= kMatchPrefixLen) return 0;
    if (std::memcmp(raw, kMatchPrefix, kMatchPrefixLen) != 0) return 0;
    std::size_t colon = kMatchPrefixLen;
    if (raw[colon] != ':') {
        if (raw[colon] != '_') return 0;
        ++colon;
        while (colon < len && raw[colon] != ':') {
            const char c = raw[colon];
            const bool ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
            if (!ok) return 0;
            ++colon;
        }
        if (colon >= len || raw[colon] != ':') return 0;
    }
    const std::size_t tail_len = len - colon;
    const std::size_t total = kIsoPrefixLen + tail_len;
    if (total > out_cap) return 0;
    std::memcpy(out, kIsoPrefix, kIsoPrefixLen);
    std::memcpy(out + kIsoPrefixLen, raw + colon, tail_len);
    return total;
}

}  // namespace modlab::nativeio
