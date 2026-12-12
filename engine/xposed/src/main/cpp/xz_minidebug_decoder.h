#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

namespace modlab::xposed {

constexpr size_t kMaxMiniDebugInfoBytes = 64u * 1024u * 1024u;

/**
 * Decompresses an XZ-compressed `.gnu_debugdata` section into an in-memory ELF buffer.
 * Supports standard LZMA2 (`0x21`) and optional ARM64 BCJ (`0x0A`) + LZMA2 filter chains.
 */
[[nodiscard]] bool DecompressXzBuffer(const uint8_t* data, size_t size,
                                      std::vector<uint8_t>& output,
                                      size_t max_output_size = kMaxMiniDebugInfoBytes) noexcept;

}  // namespace modlab::xposed
