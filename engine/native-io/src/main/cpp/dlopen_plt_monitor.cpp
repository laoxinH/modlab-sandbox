#include "dlopen_plt_monitor.h"

#include "path_redirector.h"
#include "proc_maps_protector.h"

#include <android/dlext.h>
#include <android/log.h>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <dlfcn.h>
#include <elf.h>
#include <link.h>
#include <string_view>
#include <sys/mman.h>

namespace modlab::nativeio {

namespace {

constexpr const char* kLogTag = "ModLabDlopenMon";
constexpr Elf64_Word kRelocAarch64GlobDat = 1025;
constexpr Elf64_Word kRelocAarch64JumpSlot = 1026;

using DlopenFn = void* (*)(const char* filename, int flags);
using AndroidDlopenExtFn = void* (*)(const char* filename, int flags, const android_dlextinfo* extinfo);
using LoaderDlopenFn = void* (*)(const char* filename, int flags, const void* caller_addr);
using LoaderAndroidDlopenExtFn =
    void* (*)(const char* filename, int flags, const android_dlextinfo* extinfo, const void* caller_addr);

std::atomic<void*> g_orig_dlopen{nullptr};
std::atomic<void*> g_orig_android_dlopen_ext{nullptr};
std::atomic<void*> g_orig_loader_dlopen{nullptr};
std::atomic<void*> g_orig_loader_android_dlopen_ext{nullptr};
std::atomic<DlopenPltMonitor::RefreshCallback> g_refresh_callback{nullptr};

thread_local bool g_in_dlopen_refresh = false;

class ScopedRefreshGuard final {
public:
    ScopedRefreshGuard() noexcept : previous_(g_in_dlopen_refresh) {
        g_in_dlopen_refresh = true;
    }
    ~ScopedRefreshGuard() noexcept {
        g_in_dlopen_refresh = previous_;
    }

    ScopedRefreshGuard(const ScopedRefreshGuard&) = delete;
    ScopedRefreshGuard& operator=(const ScopedRefreshGuard&) = delete;

private:
    bool previous_;
};

#if defined(__aarch64__)
inline const void* StripPacFromReturnAddress(const void* addr) noexcept {
    register std::uintptr_t lr asm("x30") = reinterpret_cast<std::uintptr_t>(addr);
    asm volatile("hint #7" : "+r"(lr));
    return reinterpret_cast<const void*>(lr);
}
#else
inline const void* StripPacFromReturnAddress(const void* addr) noexcept {
    return __builtin_extract_return_addr(const_cast<void*>(addr));
}
#endif

bool MatchesLibraryName(std::string_view path, std::string_view soname) noexcept {
    if (path.size() < soname.size() || path.compare(path.size() - soname.size(), soname.size(), soname) != 0) {
        return false;
    }
    return path.size() == soname.size() || path[path.size() - soname.size() - 1] == '/';
}

bool StartsWithPrefix(std::string_view path, std::string_view prefix) noexcept {
    return path.size() >= prefix.size() && path.compare(0, prefix.size(), prefix) == 0;
}

std::uintptr_t ResolveDynamicPtr(Elf64_Addr base, Elf64_Xword raw_ptr) noexcept {
    if (raw_ptr == 0) {
        return 0;
    }
    const auto addr = static_cast<std::uintptr_t>(raw_ptr);
    return addr >= static_cast<std::uintptr_t>(base) ? addr : static_cast<std::uintptr_t>(base) + addr;
}

struct LibdlGotLookup {
    const char* symbol_name = nullptr;
    const std::vector<MemoryRegion>* regions = nullptr;
    void* resolved = nullptr;
};

void* FindSymbolInRelaTable(
    Elf64_Addr base,
    const Elf64_Rela* table,
    std::size_t count,
    const char* strtab,
    const Elf64_Sym* symtab,
    const LibdlGotLookup& lookup) noexcept {
    for (std::size_t i = 0; i < count; ++i) {
        const Elf64_Word type = ELF64_R_TYPE(table[i].r_info);
        const Elf64_Word sym_idx = ELF64_R_SYM(table[i].r_info);
        if ((type != kRelocAarch64JumpSlot && type != kRelocAarch64GlobDat) || sym_idx == 0) {
            continue;
        }
        if (std::strcmp(strtab + symtab[sym_idx].st_name, lookup.symbol_name) != 0) {
            continue;
        }
        auto** slot = reinterpret_cast<void**>(base + table[i].r_offset);
        const MemoryRegion* region =
            FindMemoryRegion(*lookup.regions, reinterpret_cast<std::uintptr_t>(slot), sizeof(void*));
        if (region == nullptr || (region->prot & PROT_READ) == 0) {
            return nullptr;
        }
        return __atomic_load_n(slot, __ATOMIC_ACQUIRE);
    }
    return nullptr;
}

int InspectLibdlForSymbol(struct dl_phdr_info* info, std::size_t /*size*/, void* data) {
    auto* lookup = static_cast<LibdlGotLookup*>(data);
    if (info == nullptr || info->dlpi_name == nullptr || !MatchesLibraryName(info->dlpi_name, "libdl.so")) {
        return 0;
    }
    const Elf64_Dyn* dyn = nullptr;
    for (Elf64_Half i = 0; i < info->dlpi_phnum; ++i) {
        if (info->dlpi_phdr[i].p_type == PT_DYNAMIC) {
            dyn = reinterpret_cast<const Elf64_Dyn*>(info->dlpi_addr + info->dlpi_phdr[i].p_vaddr);
            break;
        }
    }
    if (dyn == nullptr) {
        return 1;
    }

    const char* strtab = nullptr;
    const Elf64_Sym* symtab = nullptr;
    const Elf64_Rela* jmprel = nullptr;
    const Elf64_Rela* rela = nullptr;
    std::size_t pltrelsz = 0;
    std::size_t relasz = 0;
    Elf64_Xword pltrel_type = DT_RELA;
    for (; dyn->d_tag != DT_NULL; ++dyn) {
        if (dyn->d_tag == DT_STRTAB) {
            strtab = reinterpret_cast<const char*>(ResolveDynamicPtr(info->dlpi_addr, dyn->d_un.d_ptr));
        } else if (dyn->d_tag == DT_SYMTAB) {
            symtab = reinterpret_cast<const Elf64_Sym*>(ResolveDynamicPtr(info->dlpi_addr, dyn->d_un.d_ptr));
        } else if (dyn->d_tag == DT_JMPREL) {
            jmprel = reinterpret_cast<const Elf64_Rela*>(ResolveDynamicPtr(info->dlpi_addr, dyn->d_un.d_ptr));
        } else if (dyn->d_tag == DT_PLTRELSZ) {
            pltrelsz = static_cast<std::size_t>(dyn->d_un.d_val);
        } else if (dyn->d_tag == DT_PLTREL) {
            pltrel_type = dyn->d_un.d_val;
        } else if (dyn->d_tag == DT_RELA) {
            rela = reinterpret_cast<const Elf64_Rela*>(ResolveDynamicPtr(info->dlpi_addr, dyn->d_un.d_ptr));
        } else if (dyn->d_tag == DT_RELASZ) {
            relasz = static_cast<std::size_t>(dyn->d_un.d_val);
        }
    }
    if (strtab == nullptr || symtab == nullptr) {
        return 1;
    }
    if (jmprel != nullptr && pltrel_type == DT_RELA && pltrelsz >= sizeof(Elf64_Rela)) {
        lookup->resolved =
            FindSymbolInRelaTable(info->dlpi_addr, jmprel, pltrelsz / sizeof(Elf64_Rela), strtab, symtab, *lookup);
    }
    if (lookup->resolved == nullptr && rela != nullptr && relasz >= sizeof(Elf64_Rela)) {
        lookup->resolved =
            FindSymbolInRelaTable(info->dlpi_addr, rela, relasz / sizeof(Elf64_Rela), strtab, symtab, *lookup);
    }
    return 1;
}

void* LookupSymbolInLibdlGot(const char* symbol_name) noexcept {
    const std::vector<MemoryRegion> regions = ReadProcessMemoryMaps();
    if (regions.empty()) {
        return nullptr;
    }
    LibdlGotLookup lookup{symbol_name, &regions, nullptr};
    dl_iterate_phdr(&InspectLibdlForSymbol, &lookup);
    return lookup.resolved;
}

void NotifyLibraryLoaded(const char* filename, int flags, void* handle) noexcept {
    if (handle == nullptr || filename == nullptr || (flags & RTLD_NOLOAD) != 0 || g_in_dlopen_refresh) {
        return;
    }
    auto cb = g_refresh_callback.load(std::memory_order_acquire);
    if (cb == nullptr) {
        return;
    }
    ScopedRefreshGuard guard;
    cb();
}

const char* RedirectDlopenPath(const char* filename, ResolvedPath& resolved) noexcept {
    return (filename != nullptr && filename[0] == '/') ? GetPathRedirector().Redirect(filename, resolved) : filename;
}

void* HookDlopen(const char* filename, int flags) {
    const void* caller = StripPacFromReturnAddress(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = RedirectDlopenPath(filename, resolved);
    void* handle = nullptr;
    if (auto* loader_fn = reinterpret_cast<LoaderDlopenFn>(g_orig_loader_dlopen.load(std::memory_order_acquire))) {
        handle = loader_fn(target, flags, caller);
    } else if (auto* orig_fn = reinterpret_cast<DlopenFn>(g_orig_dlopen.load(std::memory_order_acquire))) {
        handle = orig_fn(target, flags);
    }
    NotifyLibraryLoaded(target, flags, handle);
    return handle;
}

void* HookAndroidDlopenExt(const char* filename, int flags, const android_dlextinfo* extinfo) {
    const void* caller = StripPacFromReturnAddress(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = RedirectDlopenPath(filename, resolved);
    void* handle = nullptr;
    if (auto* loader_fn = reinterpret_cast<LoaderAndroidDlopenExtFn>(
            g_orig_loader_android_dlopen_ext.load(std::memory_order_acquire))) {
        handle = loader_fn(target, flags, extinfo, caller);
    } else if (auto* orig_fn =
                   reinterpret_cast<AndroidDlopenExtFn>(g_orig_android_dlopen_ext.load(std::memory_order_acquire))) {
        handle = orig_fn(target, flags, extinfo);
    }
    NotifyLibraryLoaded(target, flags, handle);
    return handle;
}

void* HookLoaderDlopen(const char* filename, int flags, const void* caller_addr) {
    auto* orig_fn = reinterpret_cast<LoaderDlopenFn>(g_orig_loader_dlopen.load(std::memory_order_acquire));
    const void* caller = caller_addr != nullptr ? StripPacFromReturnAddress(caller_addr) : nullptr;
    ResolvedPath resolved;
    const char* target = RedirectDlopenPath(filename, resolved);
    void* handle = orig_fn != nullptr ? orig_fn(target, flags, caller) : nullptr;
    NotifyLibraryLoaded(target, flags, handle);
    return handle;
}

void* HookLoaderAndroidDlopenExt(
    const char* filename,
    int flags,
    const android_dlextinfo* extinfo,
    const void* caller_addr) {
    auto* orig_fn = reinterpret_cast<LoaderAndroidDlopenExtFn>(
        g_orig_loader_android_dlopen_ext.load(std::memory_order_acquire));
    const void* caller = caller_addr != nullptr ? StripPacFromReturnAddress(caller_addr) : nullptr;
    ResolvedPath resolved;
    const char* target = RedirectDlopenPath(filename, resolved);
    void* handle = orig_fn != nullptr ? orig_fn(target, flags, extinfo, caller) : nullptr;
    NotifyLibraryLoaded(target, flags, handle);
    return handle;
}

const char* ResolveSymbolIfUnset(
    void* libdl_handle,
    const char* symbol_name,
    std::atomic<void*>& target) noexcept {
    if (target.load(std::memory_order_acquire) != nullptr) {
        return "cached";
    }
    void* sym = nullptr;
    const char* source = "unresolved";
    if (libdl_handle != nullptr && (sym = dlsym(libdl_handle, symbol_name)) != nullptr) {
        source = "libdl.so";
    } else if ((sym = dlsym(RTLD_DEFAULT, symbol_name)) != nullptr) {
        source = "RTLD_DEFAULT";
    } else if ((sym = dlsym(RTLD_NEXT, symbol_name)) != nullptr) {
        source = "RTLD_NEXT";
    } else if ((sym = LookupSymbolInLibdlGot(symbol_name)) != nullptr) {
        source = "libdl-got";
    }
    if (sym != nullptr) {
        void* expected = nullptr;
        target.compare_exchange_strong(expected, sym, std::memory_order_acq_rel, std::memory_order_acquire);
    }
    return source;
}

void BuildMonitorEntries(std::vector<GotHookEntry>& out) noexcept {
    constexpr auto kFilter = &DlopenPltMonitor::ShouldMonitorLibrary;
    const GotHookEntry kEntries[] = {
        {"dlopen", reinterpret_cast<void*>(&HookDlopen), &g_orig_dlopen, kFilter},
        {"android_dlopen_ext", reinterpret_cast<void*>(&HookAndroidDlopenExt), &g_orig_android_dlopen_ext, kFilter},
        {"__loader_dlopen", reinterpret_cast<void*>(&HookLoaderDlopen), &g_orig_loader_dlopen, kFilter},
        {"__loader_android_dlopen_ext", reinterpret_cast<void*>(&HookLoaderAndroidDlopenExt),
         &g_orig_loader_android_dlopen_ext, kFilter},
    };
    try {
        out.insert(out.end(), std::begin(kEntries), std::end(kEntries));
    } catch (...) {
        // Best effort under OOM.
    }
}

}  // namespace

bool DlopenPltMonitor::ShouldMonitorLibrary(const char* library_path) noexcept {
    if (library_path == nullptr || library_path[0] == '\0' || library_path[0] == '[') {
        return false;
    }
    const std::string_view view(library_path);
    if (view.find("linker64") != std::string_view::npos || view.find("[vdso]") != std::string_view::npos) {
        return false;
    }
    static constexpr std::string_view kExcludedLibs[] = {
        "libmodlab_io.so", "libmodlab_xposed.so", "libbytehook.so", "libshadowhook.so",
        "libshadowhook_nothing.so", "liblsplant.so", "libxdl.so", "libc.so", "libdl.so", "libm.so",
    };
    for (const auto& soname : kExcludedLibs) {
        if (MatchesLibraryName(view, soname)) {
            return false;
        }
    }
    if (MatchesLibraryName(view, "libnativeloader.so")) {
        return true;
    }
    static constexpr std::string_view kExcludedSystemPrefixes[] = {
        "/system/", "/system_ext/", "/apex/", "/vendor/", "/product/", "/odm/",
        "/system_dlkm/", "/vendor_dlkm/", "/odm_dlkm/",
    };
    for (const auto& prefix : kExcludedSystemPrefixes) {
        if (StartsWithPrefix(view, prefix)) {
            return false;
        }
    }
    return true;
}

void DlopenPltMonitor::Install(ElfGotPatcher& patcher, RefreshCallback callback) noexcept {
    void* libdl_handle = dlopen("libdl.so", RTLD_NOLOAD | RTLD_NOW);
    const char* dlopen_src = ResolveSymbolIfUnset(libdl_handle, "dlopen", g_orig_dlopen);
    const char* ext_src = ResolveSymbolIfUnset(libdl_handle, "android_dlopen_ext", g_orig_android_dlopen_ext);
    const char* loader_dlopen_src = ResolveSymbolIfUnset(libdl_handle, "__loader_dlopen", g_orig_loader_dlopen);
    const char* loader_ext_src =
        ResolveSymbolIfUnset(libdl_handle, "__loader_android_dlopen_ext", g_orig_loader_android_dlopen_ext);
    if (libdl_handle != nullptr) {
        dlclose(libdl_handle);
    }
    (void)dlerror();

    const void* loader_dlopen_ptr = g_orig_loader_dlopen.load(std::memory_order_acquire);
    const void* loader_ext_ptr = g_orig_loader_android_dlopen_ext.load(std::memory_order_acquire);
    const int log_prio =
        (loader_dlopen_ptr != nullptr && loader_ext_ptr != nullptr) ? ANDROID_LOG_INFO : ANDROID_LOG_WARN;
    __android_log_print(
        log_prio,
        kLogTag,
        "DlopenPltMonitor symbols: dlopen=%s android_dlopen_ext=%s __loader_dlopen=%s(%s) "
        "__loader_android_dlopen_ext=%s(%s)",
        dlopen_src,
        ext_src,
        loader_dlopen_ptr != nullptr ? "ok" : "null",
        loader_dlopen_src,
        loader_ext_ptr != nullptr ? "ok" : "null",
        loader_ext_src);

    g_refresh_callback.store(callback, std::memory_order_release);
    std::vector<GotHookEntry> entries;
    BuildMonitorEntries(entries);
    const GotPatchStats stats = patcher.PatchLoadedLibraries(entries, &DlopenPltMonitor::ShouldMonitorLibrary);
    installed_.store(true, std::memory_order_release);
    __android_log_print(
        ANDROID_LOG_INFO,
        kLogTag,
        "DlopenPltMonitor installed: patched %d slots across %d/%d scoped libraries",
        stats.slots_patched,
        stats.libraries_patched,
        stats.libraries_scanned);
}

void DlopenPltMonitor::Uninstall(ElfGotPatcher& patcher) noexcept {
    if (!installed_.exchange(false, std::memory_order_acq_rel)) {
        return;
    }
    g_refresh_callback.store(nullptr, std::memory_order_release);
    patcher.RestoreSlotsForReplacement(reinterpret_cast<void*>(&HookDlopen));
    patcher.RestoreSlotsForReplacement(reinterpret_cast<void*>(&HookAndroidDlopenExt));
    patcher.RestoreSlotsForReplacement(reinterpret_cast<void*>(&HookLoaderDlopen));
    patcher.RestoreSlotsForReplacement(reinterpret_cast<void*>(&HookLoaderAndroidDlopenExt));
}

void DlopenPltMonitor::AppendMonitorEntries(std::vector<GotHookEntry>& out) const noexcept {
    if (!installed_.load(std::memory_order_acquire)) {
        return;
    }
    BuildMonitorEntries(out);
}

bool DlopenPltMonitor::IsInstalled() const noexcept {
    return installed_.load(std::memory_order_acquire);
}

}  // namespace modlab::nativeio
