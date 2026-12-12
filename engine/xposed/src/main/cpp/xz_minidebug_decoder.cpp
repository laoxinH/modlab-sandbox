#include "xz_minidebug_decoder.h"

#include <array>
#include <cstring>

#include "lzma2_decoder.h"

namespace modlab::xposed {

namespace {

constexpr std::array<uint8_t, 6> kXzHeaderMagic = {0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00};
constexpr uint64_t kFilterArm64Bcj = 0x0Au;
constexpr uint64_t kFilterLzma2 = 0x21u;

uint32_t ComputeCrc32(const uint8_t* data, size_t size) noexcept {
    uint32_t crc = 0xFFFFFFFFu;
    for (size_t i = 0; i < size; ++i) {
        crc ^= data[i];
        for (int bit = 0; bit < 8; ++bit) {
            const uint32_t mask = -(crc & 1u);
            crc = (crc >> 1) ^ (0xEDB88320u & mask);
        }
    }
    return ~crc;
}

uint32_t ReadLe32(const uint8_t* ptr) noexcept {
    return static_cast<uint32_t>(ptr[0]) | (static_cast<uint32_t>(ptr[1]) << 8) |
           (static_cast<uint32_t>(ptr[2]) << 16) | (static_cast<uint32_t>(ptr[3]) << 24);
}

void WriteLe32(uint8_t* ptr, uint32_t value) noexcept {
    ptr[0] = static_cast<uint8_t>(value & 0xFFu);
    ptr[1] = static_cast<uint8_t>((value >> 8) & 0xFFu);
    ptr[2] = static_cast<uint8_t>((value >> 16) & 0xFFu);
    ptr[3] = static_cast<uint8_t>((value >> 24) & 0xFFu);
}

bool DecodeVli(const uint8_t* data, size_t size, size_t& pos, uint64_t& value) noexcept {
    value = 0;
    for (uint32_t i = 0; i < 9; ++i) {
        if (pos >= size) {
            return false;
        }
        const uint8_t byte = data[pos++];
        value |= static_cast<uint64_t>(byte & 0x7Fu) << (i * 7u);
        if ((byte & 0x80u) == 0) {
            return true;
        }
    }
    return false;
}

size_t CheckFieldSize(uint8_t check_type) noexcept {
    switch (check_type) {
        case 0x00:
            return 0;
        case 0x01:
            return 4;
        case 0x04:
            return 8;
        case 0x0A:
            return 32;
        default:
            return 0xFFFFu;
    }
}

void ApplyArm64BcjDecode(uint8_t* buffer, size_t size, uint32_t start_offset) noexcept {
    const size_t aligned_size = size & ~size_t{3};
    for (size_t i = 0; i < aligned_size; i += 4) {
        const uint32_t pc = start_offset + static_cast<uint32_t>(i);
        uint32_t instr = ReadLe32(buffer + i);
        if ((instr & 0xFC000000u) == 0x94000000u) {
            // BL immediate26 (PC-relative 4-byte instruction offset)
            const uint32_t src = instr & 0x03FFFFFFu;
            const uint32_t dest = (src - (pc >> 2)) & 0x03FFFFFFu;
            instr = 0x94000000u | dest;
            WriteLe32(buffer + i, instr);
        } else if ((instr & 0x9F000000u) == 0x90000000u) {
            // ADRP immediate21 (PC-relative 4KB page offset)
            const uint32_t src = ((instr >> 29) & 3u) | ((instr >> 3) & 0x001FFFFCu);
            if (((src + 0x00020000u) & 0x001C0000u) == 0) {
                uint32_t dest = src - (pc >> 12);
                dest &= 0x0003FFFFu;
                dest |= (0u - (dest & 0x00020000u)) & 0x001C0000u;
                instr = (instr & 0x9F00001Fu) | ((dest & 3u) << 29) | ((dest & 0x001FFFFCu) << 3);
                WriteLe32(buffer + i, instr);
            }
        }
    }
}

struct ParsedBlockHeader {
    size_t header_size = 0;
    bool has_arm64_bcj = false;
    uint32_t arm64_start_offset = 0;
    bool has_compressed_size = false;
    uint64_t compressed_size = 0;
    bool has_uncompressed_size = false;
    uint64_t uncompressed_size = 0;
};

bool ParseBlockHeader(const uint8_t* data, size_t size, size_t block_start,
                      ParsedBlockHeader& out) noexcept {
    const size_t header_size = (static_cast<size_t>(data[block_start]) + 1u) * 4u;
    if (header_size < 8 || block_start + header_size > size) {
        return false;
    }
    const uint32_t expected_crc = ReadLe32(data + block_start + header_size - 4);
    if (ComputeCrc32(data + block_start, header_size - 4) != expected_crc) {
        return false;
    }

    size_t pos = block_start + 1;
    const size_t header_body_end = block_start + header_size - 4;
    const uint8_t flags = data[pos++];
    const uint32_t filter_count = (flags & 0x03u) + 1u;
    if ((flags & 0x3Cu) != 0 || filter_count > 2) {
        return false;
    }

    out = ParsedBlockHeader{.header_size = header_size};
    if ((flags & 0x40u) != 0) {
        if (!DecodeVli(data, header_body_end, pos, out.compressed_size)) {
            return false;
        }
        out.has_compressed_size = true;
    }
    if ((flags & 0x80u) != 0) {
        if (!DecodeVli(data, header_body_end, pos, out.uncompressed_size)) {
            return false;
        }
        out.has_uncompressed_size = true;
    }

    bool saw_lzma2 = false;
    for (uint32_t i = 0; i < filter_count; ++i) {
        uint64_t filter_id = 0;
        uint64_t props_size = 0;
        if (!DecodeVli(data, header_body_end, pos, filter_id) ||
            !DecodeVli(data, header_body_end, pos, props_size) ||
            props_size > header_body_end - pos) {
            return false;
        }
        const bool is_last = (i + 1 == filter_count);
        if (is_last && filter_id == kFilterLzma2 && props_size == 1 && data[pos] <= 40) {
            saw_lzma2 = true;
        } else if (!is_last && filter_id == kFilterArm64Bcj &&
                   (props_size == 0 || props_size == 4)) {
            out.has_arm64_bcj = true;
            out.arm64_start_offset = props_size == 4 ? ReadLe32(data + pos) : 0u;
        } else {
            return false;
        }
        pos += static_cast<size_t>(props_size);
    }
    return saw_lzma2;
}

}  // namespace

bool DecompressXzBuffer(const uint8_t* data, size_t size, std::vector<uint8_t>& output,
                        size_t max_output_size) noexcept {
    try {
        output.clear();
        if (data == nullptr || size < 24 ||
            std::memcmp(data, kXzHeaderMagic.data(), kXzHeaderMagic.size()) != 0) {
            return false;
        }
        if (data[6] != 0x00 || (data[7] & 0xF0u) != 0) {
            return false;
        }
        if (ComputeCrc32(data + 6, 2) != ReadLe32(data + 8)) {
            return false;
        }
        const size_t check_size = CheckFieldSize(data[7] & 0x0Fu);
        if (check_size == 0xFFFFu) {
            return false;
        }

        size_t pos = 12;
        bool decoded_any_block = false;
        while (pos < size) {
            if (data[pos] == 0x00) {
                return decoded_any_block;
            }
            ParsedBlockHeader block{};
            if (!ParseBlockHeader(data, size, pos, block)) {
                return false;
            }
            pos += block.header_size;
            const size_t block_out_start = output.size();
            size_t consumed = 0;
            if (!DecodeLzma2Stream(data + pos, size - pos, max_output_size, &consumed, output)) {
                return false;
            }
            const size_t block_out_size = output.size() - block_out_start;
            if ((block.has_compressed_size && consumed != block.compressed_size) ||
                (block.has_uncompressed_size && block_out_size != block.uncompressed_size)) {
                return false;
            }
            if (block.has_arm64_bcj && block_out_size > 0) {
                ApplyArm64BcjDecode(output.data() + block_out_start, block_out_size,
                                    block.arm64_start_offset);
            }
            pos += consumed;
            const size_t pad = (4u - (consumed & 3u)) & 3u;
            if (pos + pad + check_size > size) {
                return false;
            }
            pos += pad + check_size;
            decoded_any_block = true;
        }
        return false;
    } catch (...) {
        output.clear();
        return false;
    }
}

}  // namespace modlab::xposed
