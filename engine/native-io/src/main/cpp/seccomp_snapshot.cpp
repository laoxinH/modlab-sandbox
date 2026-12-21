#include "seccomp_snapshot.h"

#include "isolated_deny_policy.h"
#include "path_redirector.h"
#include "proc_virtualizer.h"
#include "seccomp_raw_syscall.h"

#include <atomic>
#include <cstring>
#include <fcntl.h>
#include <sys/syscall.h>
#include <unistd.h>

namespace modlab::nativeio {

namespace {

alignas(64) SeccompFlatSnapshot g_snapshot_slots[2];
std::atomic<std::uint32_t> g_snapshot_slot_idx{0};
std::atomic<const SeccompFlatSnapshot*> g_active_snapshot{nullptr};

void CopyFlatPath(FlatPathStr& dst, std::string_view src) noexcept {
    const std::size_t n = src.size() < (FlatPathStr::kCap - 1) ? src.size() : (FlatPathStr::kCap - 1);
    if (n > 0) {
        std::memcpy(dst.data, src.data(), n);
    }
    dst.data[n] = '\0';
    dst.len = static_cast<std::uint16_t>(n);
}

void CopyFlatToken(FlatTokenStr& dst, std::string_view src) noexcept {
    const std::size_t n = src.size() < (FlatTokenStr::kCap - 1) ? src.size() : (FlatTokenStr::kCap - 1);
    if (n > 0) {
        std::memcpy(dst.data, src.data(), n);
    }
    dst.data[n] = '\0';
    dst.len = static_cast<std::uint16_t>(n);
}

bool HasBoundaryPrefix(const char* path, std::size_t path_len, const char* prefix, std::size_t prefix_len) noexcept {
    if (prefix_len == 0 || path_len < prefix_len) {
        return false;
    }
    if (std::memcmp(path, prefix, prefix_len) != 0) {
        return false;
    }
    if (path_len == prefix_len) {
        return true;
    }
    return prefix[prefix_len - 1] == '/' || path[prefix_len] == '/';
}

// Pure-stack POSIX path normalizer (collapses slashes, resolves . and .., trims trailing /).
bool NormalizeAbsPathOnStack(const char* raw, char* out, std::size_t out_cap, std::size_t& out_len) noexcept {
    if (raw == nullptr || raw[0] != '/' || out == nullptr || out_cap < 2) {
        return false;
    }
    std::size_t len = 0;
    const char* p = raw;
    while (*p != '\0') {
        while (*p == '/') {
            ++p;
        }
        if (*p == '\0') {
            break;
        }
        const char* seg = p;
        while (*p != '\0' && *p != '/') {
            ++p;
        }
        const std::size_t seg_len = static_cast<std::size_t>(p - seg);
        if (seg_len == 1 && seg[0] == '.') {
            continue;
        }
        if (seg_len == 2 && seg[0] == '.' && seg[1] == '.') {
            while (len > 0 && out[len - 1] != '/') {
                --len;
            }
            if (len > 0) {
                --len;
            }
            continue;
        }
        if (len + 1 + seg_len >= out_cap) {
            return false;
        }
        out[len++] = '/';
        std::memcpy(out + len, seg, seg_len);
        len += seg_len;
    }
    if (len == 0) {
        out[0] = '/';
        out[1] = '\0';
        out_len = 1;
        return true;
    }
    out[len] = '\0';
    out_len = len;
    return true;
}

std::size_t AppendUnsignedDec(char* buf, std::size_t cap, std::uint64_t val) noexcept {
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
    const std::size_t copy_n = n < cap ? n : cap;
    for (std::size_t i = 0; i < copy_n; ++i) {
        buf[i] = tmp[n - 1U - i];
    }
    return copy_n;
}

bool ParsePositiveInt(const char* s, std::size_t len, int& out_val) noexcept {
    if (s == nullptr || len == 0 || len > 10) {
        return false;
    }
    std::uint64_t acc = 0;
    for (std::size_t i = 0; i < len; ++i) {
        const unsigned char c = static_cast<unsigned char>(s[i]);
        if (c < '0' || c > '9') {
            return false;
        }
        acc = acc * 10U + static_cast<std::uint64_t>(c - '0');
        if (acc > 0x7FFFFFFFU) {
            return false;
        }
    }
    out_val = static_cast<int>(acc);
    return true;
}

SeccompProcKind ClassifyProcLeaf(const char* leaf, std::size_t len, bool isolated_active) noexcept {
    if (len == 4 && std::memcmp(leaf, "maps", 4) == 0) return SeccompProcKind::kMaps;
    if (len == 5 && std::memcmp(leaf, "smaps", 5) == 0) return SeccompProcKind::kSmaps;
    if (len == 9 && std::memcmp(leaf, "mountinfo", 9) == 0) return SeccompProcKind::kMountInfo;
    if (len == 6 && std::memcmp(leaf, "mounts", 6) == 0) return SeccompProcKind::kMounts;
    if (len == 6 && std::memcmp(leaf, "status", 6) == 0) return SeccompProcKind::kStatus;
    if (len == 7 && std::memcmp(leaf, "cmdline", 7) == 0) return SeccompProcKind::kCmdline;
    if (isolated_active) {
        if (len == 12 && std::memcmp(leaf, "attr/current", 12) == 0) return SeccompProcKind::kAttrCurrent;
        if (len == 9 && std::memcmp(leaf, "attr/prev", 9) == 0) return SeccompProcKind::kAttrPrev;
    }
    return SeccompProcKind::kNone;
}

bool IsDirFdSelfProc(int dirfd, int self_pid) noexcept {
    if (dirfd < 0 || self_pid <= 0) {
        return false;
    }
    char fd_path[48];
    std::memcpy(fd_path, "/proc/self/fd/", 14);
    const std::size_t num_len = AppendUnsignedDec(fd_path + 14, sizeof(fd_path) - 15, static_cast<std::uint64_t>(dirfd));
    fd_path[14 + num_len] = '\0';

    char target[64];
    const long len = modlab_raw_syscall6(
        SYS_readlinkat, AT_FDCWD, reinterpret_cast<long>(fd_path), reinterpret_cast<long>(target),
        static_cast<long>(sizeof(target) - 1), 0, 0);
    if (len <= 6 || len >= static_cast<long>(sizeof(target))) {
        return false;
    }
    if (std::memcmp(target, "/proc/", 6) != 0) {
        return false;
    }
    const std::size_t rest_len = static_cast<std::size_t>(len) - 6;
    if (rest_len == 4 && std::memcmp(target + 6, "self", 4) == 0) {
        return true;
    }
    int parsed = -1;
    return ParsePositiveInt(target + 6, rest_len, parsed) && parsed == self_pid;
}

}  // namespace

const SeccompFlatSnapshot* PublishSeccompSnapshot(std::string_view guest_cmdline) noexcept {
    const std::uint32_t next_idx = g_snapshot_slot_idx.fetch_add(1, std::memory_order_acq_rel) & 1U;
    SeccompFlatSnapshot& dst = g_snapshot_slots[next_idx];
    dst = SeccompFlatSnapshot{};
    dst.self_pid = static_cast<std::int32_t>(getpid());
    dst.isolated_uid = GetIsolatedUid();

    auto& redirector = GetPathRedirector();
    dst.path_redirect_enabled = redirector.IsEnabled();
    if (auto rules_snap = redirector.LoadSnapshot()) {
        for (const auto& rule : rules_snap->rules) {
            if (dst.rule_count >= SeccompFlatSnapshot::kMaxRules) break;
            if (rule.source_prefix.empty() || rule.target_prefix.empty()) continue;
            auto& entry = dst.rules[dst.rule_count++];
            CopyFlatPath(entry.src, rule.source_prefix);
            CopyFlatPath(entry.dst, rule.target_prefix);
        }
        for (const auto& root : rules_snap->protected_roots) {
            if (dst.protected_root_count >= SeccompFlatSnapshot::kMaxRoots) break;
            if (root.empty()) continue;
            CopyFlatPath(dst.protected_roots[dst.protected_root_count++], root);
        }
        for (const auto& exempt : rules_snap->exempt_prefixes) {
            if (dst.exempt_count >= SeccompFlatSnapshot::kMaxExempts) break;
            if (exempt.empty()) continue;
            CopyFlatPath(dst.exempt_prefixes[dst.exempt_count++], exempt);
        }
    }
    if (auto deny_snap = LoadIsolatedDenyPrefixes()) {
        for (const auto& deny : *deny_snap) {
            if (dst.isolated_deny_count >= SeccompFlatSnapshot::kMaxDenyPrefixes) break;
            if (deny.empty()) continue;
            CopyFlatPath(dst.isolated_deny_prefixes[dst.isolated_deny_count++], deny);
        }
    }

    auto& proc_virt = GetProcVirtualizer();
    dst.proc_stealth_enabled = proc_virt.IsEnabled();
    if (auto proc_snap = proc_virt.LoadSnapshot()) {
        for (const auto& tok : proc_snap->hide_tokens) {
            if (dst.hide_token_count >= SeccompFlatSnapshot::kMaxHideTokens) break;
            if (tok.empty()) continue;
            CopyFlatToken(dst.hide_tokens[dst.hide_token_count++], tok);
        }
        for (const auto& [from, to] : proc_snap->path_rewrites) {
            if (dst.path_rewrite_count >= SeccompFlatSnapshot::kMaxRewrites) break;
            if (from.empty()) continue;
            auto& entry = dst.path_rewrites[dst.path_rewrite_count++];
            CopyFlatPath(entry.src, from);
            CopyFlatPath(entry.dst, to);
        }
        for (const auto& [from, to] : proc_snap->reverse_readlink_rewrites) {
            if (dst.readlink_rewrite_count >= SeccompFlatSnapshot::kMaxRewrites) break;
            if (from.empty()) continue;
            auto& entry = dst.readlink_rewrites[dst.readlink_rewrite_count++];
            CopyFlatPath(entry.src, from);
            CopyFlatPath(entry.dst, to);
        }
        const std::size_t sn = proc_snap->process_short_name.size() < (sizeof(dst.process_short_name) - 1)
            ? proc_snap->process_short_name.size()
            : (sizeof(dst.process_short_name) - 1);
        if (sn > 0) {
            std::memcpy(dst.process_short_name, proc_snap->process_short_name.data(), sn);
        }
        dst.process_short_name[sn] = '\0';
        dst.process_short_name_len = static_cast<std::uint16_t>(sn);
        CopyFlatPath(dst.temp_fallback_dir, proc_snap->temp_fallback_dir);
    }

    const std::size_t cl = guest_cmdline.size() < (sizeof(dst.guest_cmdline) - 1)
        ? guest_cmdline.size()
        : (sizeof(dst.guest_cmdline) - 1);
    if (cl > 0) {
        std::memcpy(dst.guest_cmdline, guest_cmdline.data(), cl);
    }
    dst.guest_cmdline[cl] = '\0';
    dst.guest_cmdline_len = static_cast<std::uint16_t>(cl);

    g_active_snapshot.store(&dst, std::memory_order_release);
    return &dst;
}

const SeccompFlatSnapshot* LoadSeccompSnapshotAsyncSafe() noexcept {
    return g_active_snapshot.load(std::memory_order_acquire);
}

bool RedirectPathAsyncSafe(
    const SeccompFlatSnapshot& snap,
    const char* raw_path,
    char* out_buf,
    std::size_t out_cap) noexcept {
    if (!snap.path_redirect_enabled || snap.rule_count == 0 || raw_path == nullptr || raw_path[0] != '/') {
        return false;
    }
    char normalized[1024];
    std::size_t norm_len = 0;
    if (!NormalizeAbsPathOnStack(raw_path, normalized, sizeof(normalized), norm_len)) {
        return false;
    }
    for (std::uint16_t i = 0; i < snap.protected_root_count; ++i) {
        if (HasBoundaryPrefix(normalized, norm_len, snap.protected_roots[i].data, snap.protected_roots[i].len)) {
            return false;
        }
    }
    for (std::uint16_t i = 0; i < snap.exempt_count; ++i) {
        if (HasBoundaryPrefix(normalized, norm_len, snap.exempt_prefixes[i].data, snap.exempt_prefixes[i].len)) {
            return false;
        }
    }
    for (std::uint16_t i = 0; i < snap.rule_count; ++i) {
        const auto& rule = snap.rules[i];
        if (!HasBoundaryPrefix(normalized, norm_len, rule.src.data, rule.src.len)) {
            continue;
        }
        const std::size_t suffix_len = norm_len - rule.src.len;
        if (static_cast<std::size_t>(rule.dst.len) + suffix_len + 1 > out_cap) {
            return false;
        }
        std::memcpy(out_buf, rule.dst.data, rule.dst.len);
        if (suffix_len > 0) {
            std::memcpy(out_buf + rule.dst.len, normalized + rule.src.len, suffix_len);
        }
        out_buf[rule.dst.len + suffix_len] = '\0';
        return true;
    }
    return false;
}

bool IsIsolatedDeniedAsyncSafe(const SeccompFlatSnapshot& snap, const char* raw_path) noexcept {
    if (snap.isolated_deny_count == 0 || raw_path == nullptr || raw_path[0] != '/') {
        return false;
    }
    char normalized[1024];
    std::size_t norm_len = 0;
    if (!NormalizeAbsPathOnStack(raw_path, normalized, sizeof(normalized), norm_len)) {
        return false;
    }
    for (std::uint16_t i = 0; i < snap.isolated_deny_count; ++i) {
        if (HasBoundaryPrefix(
                normalized, norm_len, snap.isolated_deny_prefixes[i].data, snap.isolated_deny_prefixes[i].len)) {
            return true;
        }
    }
    return false;
}

bool MatchProcPathAsyncSafe(
    const SeccompFlatSnapshot& snap,
    int dirfd,
    const char* raw_path,
    SeccompProcKind& out_kind) noexcept {
    out_kind = SeccompProcKind::kNone;
    if (!snap.proc_stealth_enabled || raw_path == nullptr || raw_path[0] == '\0') {
        return false;
    }
    if (raw_path[0] != '/') {
        const std::size_t len = std::strlen(raw_path);
        const SeccompProcKind kind = ClassifyProcLeaf(raw_path, len, snap.isolated_uid > 0);
        if (kind == SeccompProcKind::kNone) {
            return false;
        }
        if (IsDirFdSelfProc(dirfd, snap.self_pid)) {
            out_kind = kind;
            return true;
        }
        return false;
    }
    if (std::memcmp(raw_path, "/proc/", 6) != 0) {
        return false;
    }
    const char* after_proc = raw_path + 6;
    const char* leaf = nullptr;
    if (std::memcmp(after_proc, "self/", 5) == 0) {
        leaf = after_proc + 5;
    } else if (std::memcmp(after_proc, "thread-self/", 12) == 0) {
        leaf = after_proc + 12;
    } else {
        const char* slash = std::strchr(after_proc, '/');
        if (slash == nullptr || slash == after_proc) {
            return false;
        }
        int parsed_pid = -1;
        if (!ParsePositiveInt(after_proc, static_cast<std::size_t>(slash - after_proc), parsed_pid)) {
            return false;
        }
        const int self_pid = snap.self_pid > 0 ? snap.self_pid
            : static_cast<int>(modlab_raw_syscall6(SYS_getpid, 0, 0, 0, 0, 0, 0));
        if (parsed_pid != self_pid) {
            return false;
        }
        leaf = slash + 1;
    }
    if (std::memcmp(leaf, "task/", 5) == 0) {
        const char* tid_start = leaf + 5;
        const char* tid_slash = std::strchr(tid_start, '/');
        int parsed_tid = -1;
        if (tid_slash != nullptr &&
            ParsePositiveInt(tid_start, static_cast<std::size_t>(tid_slash - tid_start), parsed_tid) &&
            parsed_tid > 0) {
            leaf = tid_slash + 1;
        }
    }
    out_kind = ClassifyProcLeaf(leaf, std::strlen(leaf), snap.isolated_uid > 0);
    return out_kind != SeccompProcKind::kNone;
}

}  // namespace modlab::nativeio
