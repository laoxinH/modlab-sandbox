#pragma once

#include <cstddef>
#include <vector>

namespace modlab::nativeio {

struct DirectGotEntry {
    const char* symbol_name = nullptr;
    void* replacement = nullptr;
    void* original = nullptr;
};

struct DirectGotPatchStats {
    int libraries_scanned = 0;
    int libraries_patched = 0;
    int slots_patched = 0;
};

/**
 * Page-size-safe ELF64 GOT/PLT fallback patcher used when ByteHook's linker dlopen monitor
 * fails on newer Android linker ABIs (e.g. Android 17 linker64 `do_dlopen` `PKv` signature).
 */
DirectGotPatchStats PatchLoadedElfsGot(const std::vector<DirectGotEntry>& entries) noexcept;

}  // namespace modlab::nativeio
