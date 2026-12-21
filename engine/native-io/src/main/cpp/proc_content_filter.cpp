#include "proc_content_filter.h"

#include "isolated_deny_policy.h"
#include "proc_vfd_table.h"

#include <cctype>
#include <charconv>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <string>
#include <string_view>
#include <fcntl.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>
#include <utility>
#include <vector>

namespace modlab::nativeio {

namespace {

bool ContainsAnyHideToken(std::string_view line, const std::vector<std::string>& tokens) noexcept {
    for (const auto& token : tokens) {
        if (!token.empty() && line.find(token) != std::string_view::npos) {
            return true;
        }
    }
    return false;
}

bool IsSmapsHeaderLine(std::string_view line) noexcept {
    if (line.empty() || !std::isxdigit(static_cast<unsigned char>(line.front()))) {
        return false;
    }
    const std::size_t space = line.find(' ');
    const std::size_t dash = line.find('-');
    return dash != std::string_view::npos && dash > 0 && (space == std::string_view::npos || dash < space);
}

bool FindMapsField(
    std::string_view line,
    std::size_t field_index,
    std::size_t& out_start,
    std::size_t& out_end) noexcept {
    std::size_t pos = 0;
    for (std::size_t i = 0; i <= field_index; ++i) {
        while (pos < line.size() && line[pos] == ' ') {
            ++pos;
        }
        if (pos >= line.size()) {
            return false;
        }
        out_start = pos;
        while (pos < line.size() && line[pos] != ' ') {
            ++pos;
        }
        out_end = pos;
    }
    return out_end > out_start;
}

std::string FormatMapsDev(std::uint64_t dev) {
    const unsigned int major = static_cast<unsigned int>((dev >> 8U) & 0xfffU);
    const unsigned int minor = static_cast<unsigned int>((dev & 0xffU) | ((dev >> 12U) & 0xfff00U));
    char buf[32];
    std::snprintf(buf, sizeof(buf), "%02x:%02x", major, minor);
    return std::string(buf);
}

void ReplaceMapsIdentityFields(std::string& line, std::string_view dev, std::string_view inode) {
    std::size_t dev_start = 0;
    std::size_t dev_end = 0;
    std::size_t inode_start = 0;
    std::size_t inode_end = 0;
    if (!FindMapsField(line, 3, dev_start, dev_end) || !FindMapsField(line, 4, inode_start, inode_end)) {
        return;
    }
    if (dev_end <= dev_start || inode_end <= inode_start) {
        return;
    }
    line.replace(inode_start, inode_end - inode_start, inode);
    line.replace(dev_start, dev_end - dev_start, dev);
}

std::string ApplyMapsIdentityRewrite(
    std::string_view original,
    std::string rewritten,
    const ProcStealthSnapshot& snap) {
    for (const auto& rule : snap.line_identity_rewrites) {
        if (rule.source_path.empty() || rule.target_path.empty()) continue;
        if (original.find(rule.source_path) == std::string_view::npos) continue;
        const std::size_t path_pos = rewritten.find(rule.target_path);
        if (path_pos == std::string::npos) continue;
        std::size_t path_end = rewritten.find(' ', path_pos);
        if (path_end == std::string::npos) path_end = rewritten.size();
        const std::string target_path = rewritten.substr(path_pos, path_end - path_pos);
        struct stat st {};
        if (syscall(SYS_newfstatat, AT_FDCWD, target_path.c_str(), &st, 0) != 0) continue;
        ReplaceMapsIdentityFields(rewritten, FormatMapsDev(static_cast<std::uint64_t>(st.st_dev)), std::to_string(static_cast<unsigned long long>(st.st_ino)));
        break;
    }
    return rewritten;
}

std::string ApplyPathRewrites(
    std::string_view line,
    const std::vector<std::pair<std::string, std::string>>& rewrites) {
    std::string result(line);
    for (const auto& [from, to] : rewrites) {
        if (from.empty()) {
            continue;
        }
        std::size_t pos = 0;
        while ((pos = result.find(from, pos)) != std::string::npos) {
            result.replace(pos, from.size(), to);
            pos += to.size();
        }
    }
    return result;
}

}  // namespace

std::string_view CanonicalProcSelfPath(ProcFileKind kind) noexcept {
    switch (kind) {
        case ProcFileKind::kMaps:
            return "/proc/self/maps";
        case ProcFileKind::kSmaps:
            return "/proc/self/smaps";
        case ProcFileKind::kMountInfo:
            return "/proc/self/mountinfo";
        case ProcFileKind::kStatus:
            return "/proc/self/status";
        case ProcFileKind::kCmdline:
            return "/proc/self/cmdline";
        case ProcFileKind::kMounts:
            return "/proc/self/mounts";
        case ProcFileKind::kAttrCurrent:
            return "/proc/self/attr/current";
        case ProcFileKind::kAttrPrev:
            return "/proc/self/attr/prev";
        case ProcFileKind::kNone:
        default:
            return {};
    }
}

bool MatchProcSelfOrPidPrefix(std::string_view path, std::string_view& out_rest) noexcept {
    if (path.size() < 11 || path.compare(0, 6, "/proc/") != 0) {
        return false;
    }
    const std::string_view after_proc = path.substr(6);
    std::string_view rest;
    if (after_proc.size() > 5 && after_proc.compare(0, 5, "self/") == 0) {
        rest = after_proc.substr(5);
    } else if (after_proc.size() > 12 && after_proc.compare(0, 12, "thread-self/") == 0) {
        rest = after_proc.substr(12);
    } else {
        const std::size_t slash = after_proc.find('/');
        if (slash == std::string_view::npos || slash == 0) {
            return false;
        }
        int parsed_pid = -1;
        const auto [ptr, ec] = std::from_chars(after_proc.data(), after_proc.data() + slash, parsed_pid);
        if (ec != std::errc() || ptr != after_proc.data() + slash || parsed_pid != static_cast<int>(getpid())) {
            return false;
        }
        rest = after_proc.substr(slash + 1);
    }
    if (rest.size() > 6 && rest.compare(0, 5, "task/") == 0) {
        const std::string_view after_task = rest.substr(5);
        const std::size_t tid_slash = after_task.find('/');
        if (tid_slash != std::string_view::npos && tid_slash > 0) {
            int parsed_tid = -1;
            const auto [ptr, ec] = std::from_chars(after_task.data(), after_task.data() + tid_slash, parsed_tid);
            if (ec == std::errc() && ptr == after_task.data() + tid_slash && parsed_tid > 0) {
                rest = after_task.substr(tid_slash + 1);
            }
        }
    }
    out_rest = rest;
    return !out_rest.empty();
}

bool ParseProcFdNumber(const char* orig_path, int& out_fd) noexcept {
    if (orig_path == nullptr) {
        return false;
    }
    std::string_view rest;
    if (!MatchProcSelfOrPidPrefix(orig_path, rest) || rest.size() <= 3 || rest.compare(0, 3, "fd/") != 0) {
        return false;
    }
    const std::string_view num = rest.substr(3);
    int fd = -1;
    const auto [ptr, ec] = std::from_chars(num.data(), num.data() + num.size(), fd);
    if (ec != std::errc() || ptr != num.data() + num.size() || fd < 0) {
        return false;
    }
    out_fd = fd;
    return true;
}

bool IsProcMapFilesPath(const char* orig_path) noexcept {
    if (orig_path == nullptr) {
        return false;
    }
    std::string_view rest;
    return MatchProcSelfOrPidPrefix(orig_path, rest) && rest.size() > 10 && rest.compare(0, 10, "map_files/") == 0;
}

bool IsHostArtOrDexArtifact(std::string_view text, const std::vector<std::string>& hide_tokens) noexcept {
    if (text.empty() || !ContainsAnyHideToken(text, hide_tokens)) {
        return false;
    }
    if (text.find("/modlab_sandbox/users/") != std::string_view::npos) {
        return false;
    }
    return text.find("/oat_primary/") != std::string_view::npos ||
        text.find("/oat/") != std::string_view::npos ||
        text.find("/code_cache/") != std::string_view::npos ||
        text.find(".odex") != std::string_view::npos ||
        text.find(".vdex") != std::string_view::npos ||
        text.find(".art") != std::string_view::npos ||
        text.find(".dex") != std::string_view::npos;
}

std::string FilterProcContent(std::string_view raw, ProcFileKind kind, const ProcStealthSnapshot& snap) {
    if (kind == ProcFileKind::kCmdline) {
        const std::string& cmd = !snap.process_cmdline.empty() ? snap.process_cmdline : snap.process_short_name;
        std::string out;
        out.reserve(cmd.size() + 1);
        out.append(cmd);
        out.push_back('\0');
        return out;
    }
    if (kind == ProcFileKind::kAttrCurrent || kind == ProcFileKind::kAttrPrev) {
        if (GetIsolatedUid() > 0 && !raw.empty()) {
            char attr_buf[256];
            const std::size_t n = RewriteIsolatedAttrContext(raw.data(), raw.size(), attr_buf, sizeof(attr_buf));
            if (n > 0) return std::string(attr_buf, n);
        }
        return std::string(raw);
    }
    std::string output;
    output.reserve(raw.size());
    bool skip_smaps_block = false;
    std::size_t pos = 0;

    while (pos < raw.size()) {
        const std::size_t nl = raw.find('\n', pos);
        const bool has_nl = (nl != std::string_view::npos);
        const std::size_t end = has_nl ? nl : raw.size();
        const std::string_view line = raw.substr(pos, end - pos);
        pos = has_nl ? (nl + 1) : raw.size();

        if (kind == ProcFileKind::kStatus) {
            const int iso_uid = GetIsolatedUid();
            if (!snap.process_short_name.empty() && line.size() >= 6 && line.compare(0, 6, "Name:\t") == 0) {
                output.append("Name:\t");
                output.append(snap.process_short_name);
            } else if (iso_uid > 0 && line.size() >= 5 && line.compare(0, 5, "Uid:\t") == 0) {
                char uid_line[64];
                const int n = std::snprintf(
                    uid_line, sizeof(uid_line), "Uid:\t%d\t%d\t%d\t%d", iso_uid, iso_uid, iso_uid, iso_uid);
                if (n > 0) output.append(uid_line, static_cast<std::size_t>(n));
            } else if (line.size() >= 11 && line.compare(0, 11, "NoNewPrivs:") == 0) {
                output.append("NoNewPrivs:\t1");
            } else if (line.size() >= 16 && line.compare(0, 16, "Seccomp_filters:") == 0) {
                output.append("Seccomp_filters:\t1");
            } else {
                output.append(line);
            }
            if (has_nl) {
                output.push_back('\n');
            }
            continue;
        }

        if (kind == ProcFileKind::kSmaps) {
            if (IsSmapsHeaderLine(line)) {
                if (IsHostArtOrDexArtifact(line, snap.hide_tokens)) {
                    char anon_buf[128];
                    const std::size_t anon_len =
                        AnonymizeMapsHeaderLine(line.data(), line.size(), anon_buf, sizeof(anon_buf));
                    skip_smaps_block = (anon_len == 0);
                    if (anon_len > 0) {
                        output.append(anon_buf, anon_len);
                        if (has_nl) output.push_back('\n');
                    }
                    continue;
                }
                std::string candidate = !snap.path_rewrites.empty()
                    ? ApplyMapsIdentityRewrite(line, ApplyPathRewrites(line, snap.path_rewrites), snap)
                    : std::string(line);
                skip_smaps_block = ContainsAnyHideToken(candidate, snap.hide_tokens);
                if (!skip_smaps_block) {
                    char norm_buf[2048];
                    const std::size_t norm_len =
                        NormalizeTruncatedAnonMapsLine(candidate.data(), candidate.size(), norm_buf, sizeof(norm_buf));
                    if (norm_len > 0) output.append(norm_buf, norm_len);
                    else output.append(candidate);
                    if (has_nl) output.push_back('\n');
                }
                continue;
            }
            if (!skip_smaps_block) {
                output.append(line);
                if (has_nl) output.push_back('\n');
            }
            continue;
        }

        if (kind == ProcFileKind::kMaps) {
            if (IsHostArtOrDexArtifact(line, snap.hide_tokens)) {
                char anon_buf[128];
                const std::size_t anon_len =
                    AnonymizeMapsHeaderLine(line.data(), line.size(), anon_buf, sizeof(anon_buf));
                if (anon_len > 0) {
                    output.append(anon_buf, anon_len);
                    if (has_nl) output.push_back('\n');
                }
                continue;
            }
            std::string candidate = !snap.path_rewrites.empty()
                ? ApplyMapsIdentityRewrite(line, ApplyPathRewrites(line, snap.path_rewrites), snap)
                : std::string(line);
            if (ContainsAnyHideToken(candidate, snap.hide_tokens)) continue;
            char norm_buf[2048];
            const std::size_t norm_len =
                NormalizeTruncatedAnonMapsLine(candidate.data(), candidate.size(), norm_buf, sizeof(norm_buf));
            if (norm_len > 0) output.append(norm_buf, norm_len);
            else output.append(candidate);
            if (has_nl) output.push_back('\n');
            continue;
        }

        if (ContainsAnyHideToken(line, snap.hide_tokens)) {
            continue;
        }
        if (!snap.path_rewrites.empty()) {
            output.append(ApplyPathRewrites(line, snap.path_rewrites));
        } else {
            output.append(line);
        }
        if (has_nl) {
            output.push_back('\n');
        }
    }
    return output;
}

}  // namespace modlab::nativeio
