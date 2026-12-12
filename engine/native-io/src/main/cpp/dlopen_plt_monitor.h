#pragma once

#include "elf_got_patcher.h"

#include <atomic>
#include <vector>

namespace modlab::nativeio {

/**
 * Monitors dynamic library loads by hooking public, stable C ABI dlopen symbols
 * (`dlopen`, `android_dlopen_ext`, `__loader_dlopen`, `__loader_android_dlopen_ext`)
 * via ElfGotPatcher, without relying on any internal linker64 mangled symbols.
 */
class DlopenPltMonitor final {
public:
    using RefreshCallback = void (*)() noexcept;

    DlopenPltMonitor() noexcept = default;
    DlopenPltMonitor(const DlopenPltMonitor&) = delete;
    DlopenPltMonitor& operator=(const DlopenPltMonitor&) = delete;

    void Install(ElfGotPatcher& patcher, RefreshCallback callback) noexcept;
    void Uninstall(ElfGotPatcher& patcher) noexcept;
    void AppendMonitorEntries(std::vector<GotHookEntry>& out) const noexcept;
    bool IsInstalled() const noexcept;

    /**
     * Returns true only for libraries whose dlopen/android_dlopen_ext calls should be monitored:
     * `libnativeloader.so` plus non-system/guest/app libraries, excluding private system/APEX/vendor
     * libraries and ModLab's own hook/runtime libraries.
     */
    static bool ShouldMonitorLibrary(const char* library_path) noexcept;

private:
    std::atomic<bool> installed_{false};
};

}  // namespace modlab::nativeio
