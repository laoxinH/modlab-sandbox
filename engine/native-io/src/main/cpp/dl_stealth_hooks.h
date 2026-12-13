#pragma once

#include "elf_got_patcher.h"
#include "proc_virtualizer.h"

#include <string>
#include <string_view>
#include <vector>

namespace modlab::nativeio {

enum class DlPathAction {
    kPassThrough = 0,
    kRewrite,
    kHide,
};

/**
 * Returns true only for non-system, non-ModLab guest libraries whose PLT/GOT entries
 * may safely receive opt-in `dl_iterate_phdr` / `dladdr` virtualization hooks.
 */
bool ShouldHookDlStealthLibrary(const char* library_path) noexcept;

/**
 * Pure decision function evaluating a linker library path against the active [ProcStealthSnapshot]:
 * - Rewrites guest sandbox paths to their canonical virtual equivalents (`kRewrite`);
 * - Hides sandbox-internal / hook-runtime libraries matching `hide_tokens` (`kHide`);
 * - Leaves system and unrelated paths untouched (`kPassThrough`).
 */
DlPathAction EvaluateDlPath(
    std::string_view raw_path,
    const ProcStealthSnapshot& snap,
    std::string& out_rewritten);

/**
 * Returns a process-lifetime stable C string pointer for rewritten `Dl_info.dli_fname` values
 * so callers never observe dangling stack buffers after `dladdr()` returns.
 */
const char* InternDlStealthPath(std::string_view path) noexcept;

/**
 * Appends opt-in `dl_iterate_phdr` and `dladdr` GOT hook entries when `ProcVirtualizer::IsEnabled()`.
 * No-op when stealth is disabled (default).
 */
void AppendDlStealthHookEntries(std::vector<GotHookEntry>& out) noexcept;

/** Restores any patched `dl_iterate_phdr` / `dladdr` GOT slots across loaded libraries. */
void RestoreDlStealthHooks(ElfGotPatcher& patcher) noexcept;

}  // namespace modlab::nativeio
