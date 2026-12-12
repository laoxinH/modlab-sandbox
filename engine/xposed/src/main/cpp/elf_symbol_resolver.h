#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>
#include <unordered_map>
#include <utility>
#include <vector>

namespace modlab::xposed {

class ElfSymbolResolver {
public:
    ElfSymbolResolver() = default;
    ~ElfSymbolResolver() noexcept;

    ElfSymbolResolver(const ElfSymbolResolver&) = delete;
    ElfSymbolResolver& operator=(const ElfSymbolResolver&) = delete;

    [[nodiscard]] bool Initialize(std::string_view soname_suffix) noexcept;

    [[nodiscard]] void* FindSymbol(std::string_view symbol_name) const noexcept;

    [[nodiscard]] void* FindSymbolByPrefix(std::string_view symbol_prefix) const noexcept;

    [[nodiscard]] bool IsInitialized() const noexcept { return initialized_; }

    [[nodiscard]] const std::string& LibraryPath() const noexcept { return library_path_; }

    [[nodiscard]] size_t MiniDebugSymbolCount() const noexcept { return minidebug_symbol_count_; }

private:
    void CloseXdlHandle() noexcept;
    bool IndexElfFile(const std::string& path, uintptr_t load_bias) noexcept;
    bool IndexElfBuffer(const uint8_t* base, size_t file_size, uintptr_t load_bias,
                        bool allow_debugdata) noexcept;
    void IndexMiniDebugData(const uint8_t* base, size_t file_size, uint64_t shoff, uint16_t shnum,
                            uint16_t shentsize, uint16_t shstrndx, uintptr_t load_bias) noexcept;
    void IndexSymbolTable(const uint8_t* base, size_t file_size, uint64_t sym_offset,
                          uint64_t sym_size, uint64_t sym_entsize, uint64_t str_offset,
                          uint64_t str_size, uintptr_t load_bias) noexcept;

    bool initialized_ = false;
    uintptr_t load_bias_ = 0;
    size_t minidebug_symbol_count_ = 0;
    void* xdl_handle_ = nullptr;
    std::string library_path_;
    std::unordered_map<std::string, uintptr_t> exact_symbols_;
    std::vector<std::pair<std::string, uintptr_t>> sorted_symbols_;
};

}  // namespace modlab::xposed
