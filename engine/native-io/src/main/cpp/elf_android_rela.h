#pragma once

#include <cstddef>
#include <cstdint>
#include <elf.h>
#include <vector>

namespace modlab::nativeio {

/**
 * Decodes Android's SLEB128-packed `DT_ANDROID_RELA` (`APS2`) relocation table
 * (used by Android 15–17 system libraries such as `libsqlite.so` for `.data.rel.ro`
 * function pointer tables) into standard `Elf64_Rela` entries.
 */
void DecodeAndroidPackedRela(
    const std::uint8_t* data,
    std::size_t size,
    std::vector<Elf64_Rela>& out) noexcept;

}  // namespace modlab::nativeio
