#include "elf_symbol_resolver.h"

#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <fcntl.h>
#include <link.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cstring>

namespace modlab::xposed {

namespace {

constexpr const char* kLogTag = "ModLabElfResolver";

class MappedFile {
public:
    MappedFile() = default;
    MappedFile(const MappedFile&) = delete;
    MappedFile& operator=(const MappedFile&) = delete;

    ~MappedFile() noexcept { Close(); }

    bool Open(const std::string& path) noexcept {
        fd_ = open(path.c_str(), O_RDONLY | O_CLOEXEC);
        if (fd_ < 0) {
            return false;
        }
        struct stat st {};
        if (fstat(fd_, &st) != 0 || st.st_size <= 0) {
            Close();
            return false;
        }
        size_ = static_cast<size_t>(st.st_size);
        void* mapped = mmap(nullptr, size_, PROT_READ, MAP_PRIVATE, fd_, 0);
        if (mapped == MAP_FAILED) {
            Close();
            return false;
        }
        data_ = static_cast<const uint8_t*>(mapped);
        return true;
    }

    void Close() noexcept {
        if (data_ != nullptr) {
            munmap(const_cast<uint8_t*>(data_), size_);
            data_ = nullptr;
            size_ = 0;
        }
        if (fd_ >= 0) {
            close(fd_);
            fd_ = -1;
        }
    }

    [[nodiscard]] const uint8_t* Data() const noexcept { return data_; }
    [[nodiscard]] size_t Size() const noexcept { return size_; }

private:
    int fd_ = -1;
    const uint8_t* data_ = nullptr;
    size_t size_ = 0;
};

struct PhdrSearchContext {
    std::string_view suffix;
    uintptr_t load_bias = 0;
    std::string matched_path;
    bool found = false;
};

bool EndsWith(std::string_view text, std::string_view suffix) noexcept {
    return text.size() >= suffix.size() && text.substr(text.size() - suffix.size()) == suffix;
}

int PhdrCallback(struct dl_phdr_info* info, size_t /*size*/, void* data) {
    auto* ctx = static_cast<PhdrSearchContext*>(data);
    if (info == nullptr || info->dlpi_name == nullptr) {
        return 0;
    }
    std::string_view name(info->dlpi_name);
    if (EndsWith(name, ctx->suffix)) {
        ctx->load_bias = static_cast<uintptr_t>(info->dlpi_addr);
        ctx->matched_path = std::string(name);
        ctx->found = true;
        return 1;
    }
    return 0;
}

bool CheckRange(uint64_t offset, uint64_t length, size_t total_size) noexcept {
    return offset <= total_size && length <= total_size - offset;
}

}  // namespace

bool ElfSymbolResolver::Initialize(std::string_view soname_suffix) noexcept {
    try {
        exact_symbols_.clear();
        sorted_symbols_.clear();
        initialized_ = false;

        PhdrSearchContext ctx{.suffix = soname_suffix};
        dl_iterate_phdr(PhdrCallback, &ctx);
        if (!ctx.found) {
            __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Library matching '%.*s' not mapped",
                                static_cast<int>(soname_suffix.size()), soname_suffix.data());
            return false;
        }

        load_bias_ = ctx.load_bias;
        library_path_ = std::move(ctx.matched_path);
        if (!IndexElfFile(library_path_, load_bias_)) {
            __android_log_print(ANDROID_LOG_WARN, kLogTag,
                                "ELF section indexing failed for %s; falling back to dlsym",
                                library_path_.c_str());
        }

        sorted_symbols_.reserve(exact_symbols_.size());
        for (const auto& [name, addr] : exact_symbols_) {
            sorted_symbols_.emplace_back(name, addr);
        }
        std::sort(sorted_symbols_.begin(), sorted_symbols_.end(),
                  [](const auto& lhs, const auto& rhs) { return lhs.first < rhs.first; });

        initialized_ = true;
        __android_log_print(ANDROID_LOG_INFO, kLogTag, "Indexed %zu symbols from %s",
                            sorted_symbols_.size(), library_path_.c_str());
        return true;
    } catch (...) {
        return false;
    }
}

bool ElfSymbolResolver::IndexElfFile(const std::string& path, uintptr_t load_bias) noexcept {
    MappedFile file;
    if (!file.Open(path) || file.Size() < sizeof(Elf64_Ehdr)) {
        return false;
    }

    const uint8_t* base = file.Data();
    const size_t file_size = file.Size();
    const auto* ehdr = reinterpret_cast<const Elf64_Ehdr*>(base);

    if (std::memcmp(ehdr->e_ident, ELFMAG, SELFMAG) != 0 || ehdr->e_ident[EI_CLASS] != ELFCLASS64) {
        return false;
    }
    if (ehdr->e_shoff == 0 || ehdr->e_shnum == 0 || ehdr->e_shentsize < sizeof(Elf64_Shdr)) {
        return false;
    }
    const uint64_t sh_table_size = static_cast<uint64_t>(ehdr->e_shnum) * ehdr->e_shentsize;
    if (!CheckRange(ehdr->e_shoff, sh_table_size, file_size)) {
        return false;
    }

    for (uint16_t i = 0; i < ehdr->e_shnum; ++i) {
        const auto* shdr = reinterpret_cast<const Elf64_Shdr*>(
            base + ehdr->e_shoff + static_cast<uint64_t>(i) * ehdr->e_shentsize);
        if (shdr->sh_type != SHT_SYMTAB && shdr->sh_type != SHT_DYNSYM) {
            continue;
        }
        if (shdr->sh_link >= ehdr->e_shnum) {
            continue;
        }
        const auto* strtab = reinterpret_cast<const Elf64_Shdr*>(
            base + ehdr->e_shoff + static_cast<uint64_t>(shdr->sh_link) * ehdr->e_shentsize);
        IndexSymbolTable(base, file_size, shdr->sh_offset, shdr->sh_size, shdr->sh_entsize,
                         strtab->sh_offset, strtab->sh_size, load_bias);
    }
    return !exact_symbols_.empty();
}

void ElfSymbolResolver::IndexSymbolTable(const uint8_t* base, size_t file_size, uint64_t sym_offset,
                                         uint64_t sym_size, uint64_t sym_entsize, uint64_t str_offset,
                                         uint64_t str_size, uintptr_t load_bias) noexcept {
    if (sym_entsize < sizeof(Elf64_Sym)) {
        return;
    }
    if (!CheckRange(sym_offset, sym_size, file_size) || !CheckRange(str_offset, str_size, file_size)) {
        return;
    }
    const char* str_base = reinterpret_cast<const char*>(base + str_offset);
    const uint64_t count = sym_size / sym_entsize;

    for (uint64_t i = 0; i < count; ++i) {
        const auto* sym =
            reinterpret_cast<const Elf64_Sym*>(base + sym_offset + i * sym_entsize);
        if (sym->st_value == 0 || sym->st_shndx == SHN_UNDEF || sym->st_name >= str_size) {
            continue;
        }
        const char* sym_name = str_base + sym->st_name;
        const size_t max_len = static_cast<size_t>(str_size - sym->st_name);
        const size_t len = strnlen(sym_name, max_len);
        if (len == 0 || len == max_len) {
            continue;
        }
        const uintptr_t runtime_addr = load_bias + static_cast<uintptr_t>(sym->st_value);
        exact_symbols_.try_emplace(std::string(sym_name, len), runtime_addr);
    }
}

void* ElfSymbolResolver::FindSymbol(std::string_view symbol_name) const noexcept {
    if (!initialized_ || symbol_name.empty()) {
        return nullptr;
    }
    try {
        std::string key(symbol_name);
        if (auto it = exact_symbols_.find(key); it != exact_symbols_.end()) {
            return reinterpret_cast<void*>(it->second);
        }
        return dlsym(RTLD_DEFAULT, key.c_str());
    } catch (...) {
        return nullptr;
    }
}

void* ElfSymbolResolver::FindSymbolByPrefix(std::string_view symbol_prefix) const noexcept {
    if (!initialized_ || symbol_prefix.empty()) {
        return nullptr;
    }
    auto it = std::lower_bound(
        sorted_symbols_.begin(), sorted_symbols_.end(), symbol_prefix,
        [](const auto& entry, std::string_view prefix) { return entry.first < prefix; });
    if (it != sorted_symbols_.end() && it->first.size() >= symbol_prefix.size() &&
        std::string_view(it->first).substr(0, symbol_prefix.size()) == symbol_prefix) {
        return reinterpret_cast<void*>(it->second);
    }
    return nullptr;
}

}  // namespace modlab::xposed
