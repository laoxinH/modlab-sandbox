#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <mutex>
#include <unordered_set>
#include <vector>

namespace modlab::nativeio {

using LibraryFilterFn = bool (*)(const char* library_path) noexcept;

struct GotHookEntry {
    const char* symbol_name = nullptr;
    void* replacement = nullptr;
    std::atomic<void*>* captured_original = nullptr;
    LibraryFilterFn library_filter = nullptr;
};

struct GotPatchStats {
    int libraries_scanned = 0;
    int libraries_patched = 0;
    int slots_patched = 0;
};

/**
 * Pure C++20 ELF64 GOT/PLT patcher for arm64-v8a Android 15-17+.
 *
 * Parses /proc/self/maps via raw syscalls to determine and restore exact original page
 * protections on every patched GOT slot, supports incremental patching for newly loaded DSOs,
 * and tracks every modified slot for clean restoration on UnregisterHook().
 */
class ElfGotPatcher final {
public:
    ElfGotPatcher() noexcept = default;
    ElfGotPatcher(const ElfGotPatcher&) = delete;
    ElfGotPatcher& operator=(const ElfGotPatcher&) = delete;

    GotPatchStats PatchLoadedLibraries(
        const std::vector<GotHookEntry>& entries,
        LibraryFilterFn library_filter = nullptr) noexcept;
    GotPatchStats PatchNewLibraries(
        const std::vector<GotHookEntry>& entries,
        LibraryFilterFn library_filter = nullptr) noexcept;
    int RestoreSlotsForReplacement(void* replacement) noexcept;
    int RestoreAllSlots() noexcept;

private:
    struct PatchedSlot {
        void** slot = nullptr;
        void* original_value = nullptr;
        void* replacement = nullptr;
    };

    GotPatchStats PatchInternalLocked(
        const std::vector<GotHookEntry>& entries,
        bool only_new,
        LibraryFilterFn library_filter) noexcept;
    int RestoreMatchingLocked(void* replacement_filter) noexcept;

    mutable std::recursive_mutex mutex_;
    std::vector<PatchedSlot> patched_slots_;
    std::unordered_set<std::uint64_t> seen_libraries_;
};

}  // namespace modlab::nativeio
