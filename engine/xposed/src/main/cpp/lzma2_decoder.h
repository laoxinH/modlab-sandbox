#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

namespace modlab::xposed {

/**
 * Self-contained C++20 LZMA2 stream decoder used to decompress ELF `.gnu_debugdata`
 * MiniDebugInfo sections on stripped Android 15-17+ `libart.so`.
 */
[[nodiscard]] bool DecodeLzma2Stream(const uint8_t* input, size_t input_size,
                                     size_t max_output_size, size_t* bytes_consumed,
                                     std::vector<uint8_t>& output) noexcept;

}  // namespace modlab::xposed
