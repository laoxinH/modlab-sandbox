#include "elf_got_fallback.h"

#include <android/log.h>
#include <cstdint>
#include <cstring>
#include <elf.h>
#include <link.h>
#include <sys/mman.h>
#include <unistd.h>

namespace modlab::nativeio {

namespace {

constexpr const char* kLogTag = "ModLabGotFallback";
constexpr Elf64_Word kRelocAarch64GlobDat = 1025;
constexpr Elf64_Word kRelocAarch64JumpSlot = 1026;

bool ShouldSkipLibrary(const char* path) noexcept {
    if (path == nullptr || path[0] == '\0') {
        return true;
    }
    static constexpr const char* kSkippedSubstrings[] = {
        "libmodlab_io.so",
        "libmodlab_xposed.so",
        "libbytehook.so",
        "libshadowhook.so",
        "libshadowhook_nothing.so",
        "liblsplant.so",
        "libxdl.so",
        "/libc.so",
        "/libdl.so",
        "/libm.so",
        "linker64",
        "[vdso]",
    };
    for (const char* skip : kSkippedSubstrings) {
        if (std::strstr(path, skip) != nullptr) {
            return true;
        }
    }
    return false;
}

std::uintptr_t ResolveDynamicPtr(Elf64_Addr base, Elf64_Xword raw_ptr) noexcept {
    if (raw_ptr == 0) {
        return 0;
    }
    const auto addr = static_cast<std::uintptr_t>(raw_ptr);
    return addr >= static_cast<std::uintptr_t>(base) ? addr : static_cast<std::uintptr_t>(base) + addr;
}

const DirectGotEntry* FindMatchingEntry(
    const char* symbol_name,
    const std::vector<DirectGotEntry>& entries) noexcept {
    if (symbol_name == nullptr || symbol_name[0] == '\0') {
        return nullptr;
    }
    for (const auto& entry : entries) {
        if (entry.symbol_name != nullptr && entry.replacement != nullptr && entry.original != nullptr &&
            std::strcmp(symbol_name, entry.symbol_name) == 0) {
            return &entry;
        }
    }
    return nullptr;
}

bool PatchGotSlot(void** slot, void* replacement, std::size_t page_size) noexcept {
    if (slot == nullptr || replacement == nullptr || page_size == 0) {
        return false;
    }
    if (*slot == replacement) {
        return false;
    }
    const auto addr = reinterpret_cast<std::uintptr_t>(slot);
    const std::uintptr_t page_start = addr & ~(page_size - 1U);
    const std::uintptr_t page_end = (addr + sizeof(void*) + page_size - 1U) & ~(page_size - 1U);
    const std::size_t protect_len = static_cast<std::size_t>(page_end - page_start);

    if (mprotect(reinterpret_cast<void*>(page_start), protect_len, PROT_READ | PROT_WRITE) != 0) {
        return false;
    }
    __atomic_store_n(slot, replacement, __ATOMIC_RELEASE);
    mprotect(reinterpret_cast<void*>(page_start), protect_len, PROT_READ);
    return true;
}

struct DynamicRelocInfo {
    const char* strtab = nullptr;
    const Elf64_Sym* symtab = nullptr;
    const Elf64_Rela* jmprel = nullptr;
    std::size_t jmprel_count = 0;
    const Elf64_Rela* rela = nullptr;
    std::size_t rela_count = 0;
};

bool ExtractDynamicRelocInfo(const struct dl_phdr_info* info, DynamicRelocInfo& out) noexcept {
    const Elf64_Dyn* dyn = nullptr;
    for (Elf64_Half i = 0; i < info->dlpi_phnum; ++i) {
        if (info->dlpi_phdr[i].p_type == PT_DYNAMIC) {
            dyn = reinterpret_cast<const Elf64_Dyn*>(info->dlpi_addr + info->dlpi_phdr[i].p_vaddr);
            break;
        }
    }
    if (dyn == nullptr) {
        return false;
    }

    std::size_t pltrelsz = 0;
    std::size_t relasz = 0;
    Elf64_Xword pltrel_type = DT_RELA;
    for (; dyn->d_tag != DT_NULL; ++dyn) {
        switch (dyn->d_tag) {
            case DT_STRTAB:
                out.strtab = reinterpret_cast<const char*>(ResolveDynamicPtr(info->dlpi_addr, dyn->d_un.d_ptr));
                break;
            case DT_SYMTAB:
                out.symtab = reinterpret_cast<const Elf64_Sym*>(ResolveDynamicPtr(info->dlpi_addr, dyn->d_un.d_ptr));
                break;
            case DT_JMPREL:
                out.jmprel = reinterpret_cast<const Elf64_Rela*>(ResolveDynamicPtr(info->dlpi_addr, dyn->d_un.d_ptr));
                break;
            case DT_PLTRELSZ:
                pltrelsz = static_cast<std::size_t>(dyn->d_un.d_val);
                break;
            case DT_PLTREL:
                pltrel_type = dyn->d_un.d_val;
                break;
            case DT_RELA:
                out.rela = reinterpret_cast<const Elf64_Rela*>(ResolveDynamicPtr(info->dlpi_addr, dyn->d_un.d_ptr));
                break;
            case DT_RELASZ:
                relasz = static_cast<std::size_t>(dyn->d_un.d_val);
                break;
            default:
                break;
        }
    }

    if (out.strtab == nullptr || out.symtab == nullptr) {
        return false;
    }
    if (out.jmprel != nullptr && pltrel_type == DT_RELA) {
        out.jmprel_count = pltrelsz / sizeof(Elf64_Rela);
    }
    if (out.rela != nullptr) {
        out.rela_count = relasz / sizeof(Elf64_Rela);
    }
    return out.jmprel_count > 0 || out.rela_count > 0;
}

int PatchRelaTable(
    Elf64_Addr base,
    const Elf64_Rela* table,
    std::size_t count,
    const DynamicRelocInfo& reloc_info,
    const std::vector<DirectGotEntry>& entries,
    std::size_t page_size) noexcept {
    int patched = 0;
    for (std::size_t i = 0; i < count; ++i) {
        const Elf64_Word type = ELF64_R_TYPE(table[i].r_info);
        if (type != kRelocAarch64JumpSlot && type != kRelocAarch64GlobDat) {
            continue;
        }
        const Elf64_Word sym_idx = ELF64_R_SYM(table[i].r_info);
        if (sym_idx == 0) {
            continue;
        }
        const char* sym_name = reloc_info.strtab + reloc_info.symtab[sym_idx].st_name;
        const DirectGotEntry* match = FindMatchingEntry(sym_name, entries);
        if (match == nullptr) {
            continue;
        }
        auto** slot = reinterpret_cast<void**>(base + table[i].r_offset);
        if (PatchGotSlot(slot, match->replacement, page_size)) {
            ++patched;
        }
    }
    return patched;
}

struct IterateContext {
    const std::vector<DirectGotEntry>* entries;
    std::size_t page_size;
    DirectGotPatchStats stats;
};

int OnLoadedElf(struct dl_phdr_info* info, std::size_t /*size*/, void* data) {
    auto* ctx = static_cast<IterateContext*>(data);
    if (info == nullptr || ShouldSkipLibrary(info->dlpi_name)) {
        return 0;
    }
    ctx->stats.libraries_scanned++;
    DynamicRelocInfo reloc_info;
    if (!ExtractDynamicRelocInfo(info, reloc_info)) {
        return 0;
    }
    int patched = 0;
    if (reloc_info.jmprel != nullptr && reloc_info.jmprel_count > 0) {
        patched += PatchRelaTable(
            info->dlpi_addr,
            reloc_info.jmprel,
            reloc_info.jmprel_count,
            reloc_info,
            *ctx->entries,
            ctx->page_size);
    }
    if (reloc_info.rela != nullptr && reloc_info.rela_count > 0) {
        patched += PatchRelaTable(
            info->dlpi_addr,
            reloc_info.rela,
            reloc_info.rela_count,
            reloc_info,
            *ctx->entries,
            ctx->page_size);
    }
    if (patched > 0) {
        ctx->stats.libraries_patched++;
        ctx->stats.slots_patched += patched;
    }
    return 0;
}

}  // namespace

DirectGotPatchStats PatchLoadedElfsGot(const std::vector<DirectGotEntry>& entries) noexcept {
    const long raw_page = sysconf(_SC_PAGESIZE);
    const std::size_t page_size = raw_page > 0 ? static_cast<std::size_t>(raw_page) : 4096U;
    IterateContext ctx{&entries, page_size, {}};
    dl_iterate_phdr(&OnLoadedElf, &ctx);
    __android_log_print(
        ANDROID_LOG_INFO,
        kLogTag,
        "Direct ELF GOT fallback patched %d slots across %d/%d libraries (pageSize=%zu)",
        ctx.stats.slots_patched,
        ctx.stats.libraries_patched,
        ctx.stats.libraries_scanned,
        page_size);
    return ctx.stats;
}

}  // namespace modlab::nativeio
