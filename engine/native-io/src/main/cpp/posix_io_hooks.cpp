#include "posix_io_hooks.h"

#include "native_io_status.h"
#include "path_redirector.h"
#include "plt_hook_backend.h"

#include <android/log.h>
#include <cerrno>
#include <cstdarg>
#include <cstdio>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

namespace modlab::nativeio {

namespace {

constexpr const char* kLogTag = "ModLabPosixHooks";

struct SymbolHookSpec {
    const char* symbol_name;
    void* replacement;
};

bool HasOpenModeFlag(int flags) noexcept {
#ifdef O_TMPFILE
    return (flags & O_CREAT) != 0 || (flags & O_TMPFILE) == O_TMPFILE;
#else
    return (flags & O_CREAT) != 0;
#endif
}

int HookOpenat(int dirfd, const char* path, int flags, ...) {
    PltCallScope scope(__builtin_return_address(0));
    mode_t mode = 0;
    const bool has_mode = HasOpenModeFlag(flags);
    if (has_mode) {
        va_list args;
        va_start(args, flags);
        mode = static_cast<mode_t>(va_arg(args, unsigned int));
        va_end(args);
    }
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    if (has_mode) {
        return CallOriginal(&HookOpenat, dirfd, target, flags, mode);
    }
    return CallOriginal(&HookOpenat, dirfd, target, flags);
}

int HookOpenat64(int dirfd, const char* path, int flags, ...) {
    PltCallScope scope(__builtin_return_address(0));
    mode_t mode = 0;
    const bool has_mode = HasOpenModeFlag(flags);
    if (has_mode) {
        va_list args;
        va_start(args, flags);
        mode = static_cast<mode_t>(va_arg(args, unsigned int));
        va_end(args);
    }
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    if (has_mode) {
        return CallOriginal(&HookOpenat64, dirfd, target, flags, mode);
    }
    return CallOriginal(&HookOpenat64, dirfd, target, flags);
}

int HookFaccessat(int dirfd, const char* path, int mode, int flags) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    return CallOriginal(&HookFaccessat, dirfd, target, mode, flags);
}

int HookFstatat(int dirfd, const char* path, struct stat* statbuf, int flags) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    return CallOriginal(&HookFstatat, dirfd, target, statbuf, flags);
}

int HookStatx(int dirfd, const char* path, int flags, unsigned int mask, struct statx* statxbuf) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    return CallOriginal(&HookStatx, dirfd, target, flags, mask, statxbuf);
}

int HookUnlinkat(int dirfd, const char* path, int flags) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    return CallOriginal(&HookUnlinkat, dirfd, target, flags);
}

int HookRenameat2(
    int olddirfd,
    const char* oldpath,
    int newdirfd,
    const char* newpath,
    unsigned int flags) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved_old;
    ResolvedPath resolved_new;
    const char* target_old = GetPathRedirector().Redirect(oldpath, resolved_old);
    const char* target_new = GetPathRedirector().Redirect(newpath, resolved_new);
    return CallOriginal(&HookRenameat2, olddirfd, target_old, newdirfd, target_new, flags);
}

ssize_t HookReadlinkat(int dirfd, const char* path, char* buf, size_t bufsiz) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    return CallOriginal(&HookReadlinkat, dirfd, target, buf, bufsiz);
}

int HookMkdirat(int dirfd, const char* path, mode_t mode) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    return CallOriginal(&HookMkdirat, dirfd, target, mode);
}

int HookExecve(const char* pathname, char* const argv[], char* const envp[]) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(pathname, resolved);
    return CallOriginal(&HookExecve, target, argv, envp);
}

const std::array<SymbolHookSpec, PosixIoHookManager::kCoreSymbolCount> kCoreHookSpecs{{
    {"openat", reinterpret_cast<void*>(&HookOpenat)},
    {"openat64", reinterpret_cast<void*>(&HookOpenat64)},
    {"faccessat", reinterpret_cast<void*>(&HookFaccessat)},
    {"fstatat", reinterpret_cast<void*>(&HookFstatat)},
    {"statx", reinterpret_cast<void*>(&HookStatx)},
    {"unlinkat", reinterpret_cast<void*>(&HookUnlinkat)},
    {"renameat2", reinterpret_cast<void*>(&HookRenameat2)},
    {"readlinkat", reinterpret_cast<void*>(&HookReadlinkat)},
    {"mkdirat", reinterpret_cast<void*>(&HookMkdirat)},
    {"execve", reinterpret_cast<void*>(&HookExecve)},
}};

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
    for (std::size_t i = 0; i < kCoreHookSpecs.size(); ++i) {
        const auto& spec = kCoreHookSpecs[i];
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
        RollbackInstalledLocked(kCoreHookSpecs.size());
        return refresh_status;
    }

    active_hook_count_.store(static_cast<int>(kCoreHookSpecs.size()), std::memory_order_release);
    hooks_installed_.store(true, std::memory_order_release);
    GetPathRedirector().SetEnabled(true);
    __android_log_print(ANDROID_LOG_INFO, kLogTag, "Installed %zu POSIX IO PLT hooks", kCoreHookSpecs.size());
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
