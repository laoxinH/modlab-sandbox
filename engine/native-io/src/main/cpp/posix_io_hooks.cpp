#include "posix_io_hooks.h"

#include "native_io_status.h"
#include "path_redirector.h"
#include "plt_hook_backend.h"
#include "posix_io_callbacks.h"

#include <android/log.h>
#include <cerrno>

namespace modlab::nativeio {

namespace {

constexpr const char* kLogTag = "ModLabPosixHooks";

int NormalizeBackendStatus(int status) noexcept {
    if (status == kStatusOk) {
        return kStatusOk;
    }
    if (status == -ENOSYS) {
        return kStatusBackendUnsupported;
    }
    return status < 0 ? status : -status;
}

}  // namespace

int PosixIoHookManager::Initialize(bool debug) noexcept {
    std::lock_guard<std::mutex> lock(lifecycle_mutex_);
    if (initialized_.load(std::memory_order_acquire)) {
        return kStatusOk;
    }
    auto& backend = GetPltHookBackend();
    const int status = NormalizeBackendStatus(backend.Initialize(debug));
    if (status == kStatusOk) {
        initialized_.store(true, std::memory_order_release);
    }
    return status;
}

int PosixIoHookManager::EnableInterception() noexcept {
    std::lock_guard<std::mutex> lock(lifecycle_mutex_);
    if (!initialized_.load(std::memory_order_acquire)) {
        return kStatusNotInitialized;
    }
    if (hooks_installed_.load(std::memory_order_acquire)) {
        GetPathRedirector().SetEnabled(true);
        return kStatusOk;
    }

    auto& backend = GetPltHookBackend();
    const SymbolHookSpec* specs = GetPosixHookSpecs();
    for (std::size_t i = 0; i < kCoreSymbolCount; ++i) {
        const auto& spec = specs[i];
        void* original = nullptr;
        PltHookHandle handle = backend.RegisterSymbolHook(spec.symbol_name, spec.replacement, &original);
        if (handle == nullptr) {
            __android_log_print(
                ANDROID_LOG_ERROR,
                kLogTag,
                "Failed to register PLT hook for symbol=%s",
                spec.symbol_name);
            RollbackInstalledLocked(i);
            return kStatusHookInstallFailed;
        }
        slots_[i] = HookSlot{spec.symbol_name, handle, original};
    }

    const int refresh_status = NormalizeBackendStatus(backend.RefreshLoadedLibraries());
    if (refresh_status != kStatusOk) {
        RollbackInstalledLocked(kCoreSymbolCount);
        return refresh_status;
    }

    active_hook_count_.store(static_cast<int>(kCoreSymbolCount), std::memory_order_release);
    hooks_installed_.store(true, std::memory_order_release);
    GetPathRedirector().SetEnabled(true);
    __android_log_print(ANDROID_LOG_INFO, kLogTag, "Installed %zu POSIX IO PLT hooks", kCoreSymbolCount);
    return kStatusOk;
}

int PosixIoHookManager::DisableInterception() noexcept {
    std::lock_guard<std::mutex> lock(lifecycle_mutex_);
    GetPathRedirector().SetEnabled(false);
    if (!hooks_installed_.load(std::memory_order_acquire)) {
        return kStatusOk;
    }

    auto& backend = GetPltHookBackend();
    int final_status = kStatusOk;
    for (std::size_t i = slots_.size(); i > 0; --i) {
        auto& slot = slots_[i - 1];
        if (slot.handle != nullptr) {
            const int status = backend.UnregisterHook(slot.handle);
            if (status != kStatusOk) {
                __android_log_print(
                    ANDROID_LOG_ERROR,
                    kLogTag,
                    "Failed to unregister PLT hook for symbol=%s status=%d",
                    slot.symbol_name != nullptr ? slot.symbol_name : "unknown",
                    status);
                final_status = kStatusHookUninstallFailed;
            }
        }
        slot = HookSlot{};
    }

    active_hook_count_.store(0, std::memory_order_release);
    hooks_installed_.store(false, std::memory_order_release);
    return final_status;
}

int PosixIoHookManager::RefreshLoadedLibraries() noexcept {
    std::lock_guard<std::mutex> lock(lifecycle_mutex_);
    if (!initialized_.load(std::memory_order_acquire)) {
        return kStatusNotInitialized;
    }
    return NormalizeBackendStatus(GetPltHookBackend().RefreshLoadedLibraries());
}

bool PosixIoHookManager::IsInitialized() const noexcept {
    return initialized_.load(std::memory_order_acquire);
}

bool PosixIoHookManager::IsInterceptionEnabled() const noexcept {
    return hooks_installed_.load(std::memory_order_acquire) && GetPathRedirector().IsEnabled();
}

int PosixIoHookManager::ActiveHookCount() const noexcept {
    return active_hook_count_.load(std::memory_order_acquire);
}

void PosixIoHookManager::RollbackInstalledLocked(std::size_t count) noexcept {
    auto& backend = GetPltHookBackend();
    for (std::size_t i = count; i > 0; --i) {
        auto& slot = slots_[i - 1];
        if (slot.handle != nullptr) {
            backend.UnregisterHook(slot.handle);
        }
        slot = HookSlot{};
    }
    active_hook_count_.store(0, std::memory_order_release);
    hooks_installed_.store(false, std::memory_order_release);
}

PosixIoHookManager& GetPosixIoHookManager() noexcept {
    static PosixIoHookManager instance;
    return instance;
}

}  // namespace modlab::nativeio
