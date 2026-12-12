#pragma once

#include <atomic>
#include <cstddef>
#include <memory>
#include <string>
#include <string_view>
#include <vector>

namespace modlab::nativeio {

/**
 * Stack-backed RAII path buffer with automatic heap fallback for paths exceeding 1023 bytes.
 * Eliminates raw malloc/free leaks and avoids heap allocations on the POSIX IO hot path.
 */
class ResolvedPath final {
public:
    static constexpr std::size_t kStackCapacity = 1024;

    ResolvedPath() noexcept = default;
    ResolvedPath(const ResolvedPath&) = delete;
    ResolvedPath& operator=(const ResolvedPath&) = delete;

    void Clear() noexcept;
    bool Assign(std::string_view value) noexcept;
    bool AssignConcat(std::string_view prefix, std::string_view suffix) noexcept;

    const char* c_str() const noexcept;
    std::string_view View() const noexcept;
    std::size_t Size() const noexcept { return size_; }
    bool Empty() const noexcept { return size_ == 0; }
    bool IsRedirected() const noexcept { return redirected_; }
    void MarkRedirected(bool redirected) noexcept { redirected_ = redirected; }

private:
    char stack_buf_[kStackCapacity] = {};
    std::string heap_buf_;
    std::size_t size_ = 0;
    bool use_heap_ = false;
    bool redirected_ = false;
};

struct RedirectRule {
    std::string source_prefix;
    std::string target_prefix;
};

struct RuleSnapshot {
    // Sorted by source_prefix.size() descending for O(N) longest-prefix-first lookup.
    std::vector<RedirectRule> rules;
    // Normalized sandbox roots and all target prefixes; prevents recursive redirection.
    std::vector<std::string> protected_roots;
    // Normalized pass-through prefixes that bypass redirection.
    std::vector<std::string> exempt_prefixes;
};

/**
 * Thread-safe immutable-snapshot path prefix redirector.
 *
 * Readers atomically load a shared_ptr<const RuleSnapshot> (RCU-style) without taking locks
 * on the hot path; writers build a new normalized snapshot and atomically publish it.
 */
class PathRedirector final {
public:
    PathRedirector() noexcept;
    PathRedirector(const PathRedirector&) = delete;
    PathRedirector& operator=(const PathRedirector&) = delete;

    int ReplaceRules(
        std::vector<RedirectRule> rules,
        std::vector<std::string> sandbox_roots = {},
        std::vector<std::string> exempt_prefixes = {}) noexcept;

    void ClearRules() noexcept;
    void SetEnabled(bool enabled) noexcept;
    bool IsEnabled() const noexcept;
    std::size_t RuleCount() const noexcept;
    std::shared_ptr<const RuleSnapshot> LoadSnapshot() const noexcept;

    /**
     * Redirects [raw_path] into [out] when redirection is enabled and a rule matches.
     * Returns [out.c_str()] when redirected, or [raw_path] unchanged otherwise.
     */
    const char* Redirect(const char* raw_path, ResolvedPath& out) const noexcept;

    /** Normalizes an absolute POSIX path (collapses slashes, resolves . and .., trims trailing /). */
    static bool NormalizePath(std::string_view input, ResolvedPath& out) noexcept;

    /** Checks whether [path] equals [prefix] or sits directly under [prefix] on a '/' boundary. */
    static bool HasPathPrefix(std::string_view path, std::string_view prefix) noexcept;

private:
    std::shared_ptr<const RuleSnapshot> snapshot_;
    std::atomic<bool> enabled_{false};
};

PathRedirector& GetPathRedirector() noexcept;

}  // namespace modlab::nativeio
