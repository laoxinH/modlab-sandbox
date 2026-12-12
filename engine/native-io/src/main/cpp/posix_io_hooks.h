#pragma once

#include "plt_hook_backend.h"
#include "posix_io_callbacks.h"

#include <array>
#include <atomic>
#include <cstddef>
#include <mutex>

namespace modlab::nativeio {

/**
 * Coordinates lifecycle of the core POSIX IO PLT hooks strictly through PltHookBackend.
 *
 * Hook callbacks never lock the lifecycle mutex on the IO hot path; they read immutable
 * snapshots from PathRedirector and delegate original calls through CallOriginal().
 */
class PosixIoHookManager final {
public:
    static constexpr std::size_t kCoreSymbolCount = kPosixHookSpecCount;

    PosixIoHookManager() noexcept = default;
    PosixIoHookManager(const PosixIoHookManager&) = delete;
    PosixIoHookManager& operator=(const PosixIoHookManager&) = delete;

    int Initialize(bool debug) noexcept;
    int EnableInterception() noexcept;
    int DisableInterception() noexcept;
    int RefreshLoadedLibraries() noexcept;

    bool IsInitialized() const noexcept;
    bool IsInterceptionEnabled() const noexcept;
    int ActiveHookCount() const noexcept;

private:
    struct HookSlot {
        const char* symbol_name = nullptr;
        PltHookHandle handle = nullptr;
        void* original = nullptr;
    };

    void RollbackInstalledLocked(std::size_t count) noexcept;

    mutable std::mutex lifecycle_mutex_;
    std::array<HookSlot, kCoreSymbolCount> slots_{};
    std::atomic<bool> initialized_{false};
    std::atomic<bool> hooks_installed_{false};
    std::atomic<int> active_hook_count_{0};
};

PosixIoHookManager& GetPosixIoHookManager() noexcept;

}  // namespace modlab::nativeio
