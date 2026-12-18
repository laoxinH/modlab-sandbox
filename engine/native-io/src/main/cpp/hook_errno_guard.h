#pragma once

#include <cerrno>

namespace modlab::nativeio {

/**
 * Keeps caller-visible `errno` stable across hook callbacks.
 *
 * Bionic and guest code legitimately inspect `errno` after a *successful* call (for example
 * Hunter's raw `/proc/self/status` and `prctl` cross-view probes). Hooks frequently run extra
 * syscalls internally (stat identity alignment, mountinfo refresh, proc virtualization) which
 * may leave a stale ENOENT behind. Restoring the pre-call value on success keeps the hook
 * transparent to those callers while preserving the native failure contract.
 */
class SuccessErrnoGuard final {
public:
    SuccessErrnoGuard() noexcept : saved_(errno) {}

    void MarkSuccess(bool success) noexcept { restore_ = success; }

    ~SuccessErrnoGuard() noexcept {
        if (restore_) {
            errno = saved_;
        }
    }

    SuccessErrnoGuard(const SuccessErrnoGuard&) = delete;
    SuccessErrnoGuard& operator=(const SuccessErrnoGuard&) = delete;

private:
    int saved_;
    bool restore_ = false;
};

}  // namespace modlab::nativeio
