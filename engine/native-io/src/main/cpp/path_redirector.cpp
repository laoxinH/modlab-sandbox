#include "path_redirector.h"

#include "native_io_status.h"

#include <algorithm>
#include <array>
#include <cstring>
#include <new>
#include <unordered_map>
#include <unordered_set>

namespace modlab::nativeio {

namespace {

constexpr std::size_t kInlineSegmentCapacity = 64;

bool IsAbsolutePath(std::string_view path) noexcept {
    return !path.empty() && path.front() == '/';
}

std::string NormalizeToString(std::string_view input) {
    ResolvedPath normalized;
    if (!PathRedirector::NormalizePath(input, normalized)) {
        return {};
    }
    return std::string(normalized.View());
}

void DeduplicateAndSortPrefixes(std::vector<std::string>& prefixes) {
    std::unordered_set<std::string> seen;
    std::vector<std::string> unique;
    unique.reserve(prefixes.size());
    for (auto& raw : prefixes) {
        if (!IsAbsolutePath(raw)) {
            continue;
        }
        std::string norm = NormalizeToString(raw);
        if (!norm.empty() && seen.insert(norm).second) {
            unique.push_back(std::move(norm));
        }
    }
    std::sort(unique.begin(), unique.end(), [](const std::string& a, const std::string& b) {
        if (a.size() != b.size()) {
            return a.size() > b.size();
        }
        return a < b;
    });
    prefixes = std::move(unique);
}

bool MatchesAnyPrefix(std::string_view path, const std::vector<std::string>& prefixes) noexcept {
    for (const auto& prefix : prefixes) {
        if (PathRedirector::HasPathPrefix(path, prefix)) {
            return true;
        }
    }
    return false;
}

template <typename SegmentList>
bool WriteNormalizedSegments(const SegmentList& segments, std::size_t count, ResolvedPath& out) noexcept {
    if (count == 0) {
        return out.Assign("/");
    }

    std::size_t total_len = 0;
    for (std::size_t i = 0; i < count; ++i) {
        total_len += 1 + segments[i].size();
    }

    if (total_len < ResolvedPath::kStackCapacity) {
        char buf[ResolvedPath::kStackCapacity];
        std::size_t pos = 0;
        for (std::size_t i = 0; i < count; ++i) {
            buf[pos++] = '/';
            std::memcpy(buf + pos, segments[i].data(), segments[i].size());
            pos += segments[i].size();
        }
        return out.Assign(std::string_view(buf, pos));
    }

    try {
        std::string assembled;
        assembled.reserve(total_len);
        for (std::size_t i = 0; i < count; ++i) {
            assembled.push_back('/');
            assembled.append(segments[i]);
        }
        return out.Assign(assembled);
    } catch (...) {
        return false;
    }
}

}  // namespace

void ResolvedPath::Clear() noexcept {
    stack_buf_[0] = '\0';
    heap_buf_.clear();
    size_ = 0;
    use_heap_ = false;
    redirected_ = false;
}

bool ResolvedPath::Assign(std::string_view value) noexcept {
    if (value.size() < kStackCapacity) {
        if (!value.empty()) {
            std::memcpy(stack_buf_, value.data(), value.size());
        }
        stack_buf_[value.size()] = '\0';
        size_ = value.size();
        use_heap_ = false;
        return true;
    }
    try {
        heap_buf_.assign(value.data(), value.size());
        size_ = heap_buf_.size();
        use_heap_ = true;
        return true;
    } catch (...) {
        Clear();
        return false;
    }
}

bool ResolvedPath::AssignConcat(std::string_view prefix, std::string_view suffix) noexcept {
    const std::size_t total = prefix.size() + suffix.size();
    if (total < kStackCapacity) {
        if (!prefix.empty()) {
            std::memcpy(stack_buf_, prefix.data(), prefix.size());
        }
        if (!suffix.empty()) {
            std::memcpy(stack_buf_ + prefix.size(), suffix.data(), suffix.size());
        }
        stack_buf_[total] = '\0';
        size_ = total;
        use_heap_ = false;
        return true;
    }
    try {
        heap_buf_.clear();
        heap_buf_.reserve(total);
        heap_buf_.append(prefix);
        heap_buf_.append(suffix);
        size_ = heap_buf_.size();
        use_heap_ = true;
        return true;
    } catch (...) {
        Clear();
        return false;
    }
}

const char* ResolvedPath::c_str() const noexcept {
    return use_heap_ ? heap_buf_.c_str() : stack_buf_;
}

std::string_view ResolvedPath::View() const noexcept {
    return std::string_view(c_str(), size_);
}

PathRedirector::PathRedirector() noexcept : snapshot_(std::make_shared<const RuleSnapshot>()) {}

int PathRedirector::ReplaceRules(
    std::vector<RedirectRule> rules,
    std::vector<std::string> sandbox_roots,
    std::vector<std::string> exempt_prefixes) noexcept {
    try {
        auto next = std::make_shared<RuleSnapshot>();
        std::unordered_map<std::string, std::string> deduped;
        deduped.reserve(rules.size());

        for (const auto& rule : rules) {
            if (!IsAbsolutePath(rule.source_prefix) || !IsAbsolutePath(rule.target_prefix)) {
                return kStatusInvalidArgument;
            }
            std::string src = NormalizeToString(rule.source_prefix);
            std::string dst = NormalizeToString(rule.target_prefix);
            if (src.empty() || dst.empty()) {
                return kStatusInvalidArgument;
            }
            if (src == dst) {
                continue;
            }
            deduped[std::move(src)] = std::move(dst);
        }

        next->rules.reserve(deduped.size());
        next->protected_roots = std::move(sandbox_roots);
        next->protected_roots.reserve(next->protected_roots.size() + deduped.size());
        for (auto& [src, dst] : deduped) {
            next->protected_roots.push_back(dst);
            next->rules.push_back(RedirectRule{std::move(src), std::move(dst)});
        }

        std::sort(next->rules.begin(), next->rules.end(), [](const RedirectRule& a, const RedirectRule& b) {
            if (a.source_prefix.size() != b.source_prefix.size()) {
                return a.source_prefix.size() > b.source_prefix.size();
            }
            return a.source_prefix < b.source_prefix;
        });

        DeduplicateAndSortPrefixes(next->protected_roots);
        next->exempt_prefixes = std::move(exempt_prefixes);
        DeduplicateAndSortPrefixes(next->exempt_prefixes);

        std::atomic_store_explicit(&snapshot_, std::shared_ptr<const RuleSnapshot>(std::move(next)),
                                   std::memory_order_release);
        return kStatusOk;
    } catch (const std::bad_alloc&) {
        return kStatusOutOfMemory;
    } catch (...) {
        return kStatusRuleSyncFailed;
    }
}

void PathRedirector::ClearRules() noexcept {
    try {
        auto empty = std::make_shared<const RuleSnapshot>();
        std::atomic_store_explicit(&snapshot_, std::move(empty), std::memory_order_release);
    } catch (...) {
        std::atomic_store_explicit(&snapshot_, std::shared_ptr<const RuleSnapshot>(), std::memory_order_release);
    }
}

void PathRedirector::SetEnabled(bool enabled) noexcept {
    enabled_.store(enabled, std::memory_order_release);
}

bool PathRedirector::IsEnabled() const noexcept {
    return enabled_.load(std::memory_order_acquire);
}

std::size_t PathRedirector::RuleCount() const noexcept {
    auto snap = LoadSnapshot();
    return snap ? snap->rules.size() : 0;
}

std::shared_ptr<const RuleSnapshot> PathRedirector::LoadSnapshot() const noexcept {
    return std::atomic_load_explicit(&snapshot_, std::memory_order_acquire);
}

const char* PathRedirector::Redirect(const char* raw_path, ResolvedPath& out) const noexcept {
    out.MarkRedirected(false);
    if (!IsEnabled() || raw_path == nullptr || raw_path[0] != '/') {
        return raw_path;
    }

    auto snap = LoadSnapshot();
    if (!snap || snap->rules.empty()) {
        return raw_path;
    }

    ResolvedPath normalized;
    if (!NormalizePath(raw_path, normalized)) {
        return raw_path;
    }
    const std::string_view norm_view = normalized.View();

    if (MatchesAnyPrefix(norm_view, snap->protected_roots) ||
        MatchesAnyPrefix(norm_view, snap->exempt_prefixes)) {
        return raw_path;
    }

    for (const auto& rule : snap->rules) {
        if (!HasPathPrefix(norm_view, rule.source_prefix)) {
            continue;
        }
        const std::string_view suffix =
            (rule.source_prefix == "/") ? norm_view : norm_view.substr(rule.source_prefix.size());
        const bool ok = (rule.target_prefix == "/" && !suffix.empty())
                            ? out.Assign(suffix)
                            : out.AssignConcat(rule.target_prefix, suffix);
        if (!ok) {
            return raw_path;
        }
        out.MarkRedirected(true);
        return out.c_str();
    }

    return raw_path;
}

bool PathRedirector::NormalizePath(std::string_view input, ResolvedPath& out) noexcept {
    out.Clear();
    if (!IsAbsolutePath(input)) {
        return false;
    }

    std::array<std::string_view, kInlineSegmentCapacity> stack_segments{};
    std::vector<std::string_view> heap_segments;
    std::size_t stack_count = 0;
    bool overflowed = false;

    std::size_t i = 0;
    const std::size_t n = input.size();
    while (i < n) {
        while (i < n && input[i] == '/') {
            ++i;
        }
        if (i >= n) {
            break;
        }
        const std::size_t start = i;
        while (i < n && input[i] != '/') {
            ++i;
        }
        const std::string_view seg = input.substr(start, i - start);
        if (seg == ".") {
            continue;
        }
        if (seg == "..") {
            if (overflowed) {
                if (!heap_segments.empty()) {
                    heap_segments.pop_back();
                }
            } else if (stack_count > 0) {
                --stack_count;
            }
            continue;
        }

        if (!overflowed) {
            if (stack_count < kInlineSegmentCapacity) {
                stack_segments[stack_count++] = seg;
                continue;
            }
            try {
                heap_segments.assign(stack_segments.begin(), stack_segments.end());
                overflowed = true;
            } catch (...) {
                return false;
            }
        }
        try {
            heap_segments.push_back(seg);
        } catch (...) {
            return false;
        }
    }

    return overflowed ? WriteNormalizedSegments(heap_segments, heap_segments.size(), out)
                      : WriteNormalizedSegments(stack_segments, stack_count, out);
}

bool PathRedirector::HasPathPrefix(std::string_view path, std::string_view prefix) noexcept {
    if (prefix.empty() || path.size() < prefix.size()) {
        return false;
    }
    if (path.compare(0, prefix.size(), prefix) != 0) {
        return false;
    }
    if (prefix == "/") {
        return true;
    }
    return path.size() == prefix.size() || path[prefix.size()] == '/';
}

PathRedirector& GetPathRedirector() noexcept {
    static PathRedirector instance;
    return instance;
}

}  // namespace modlab::nativeio
