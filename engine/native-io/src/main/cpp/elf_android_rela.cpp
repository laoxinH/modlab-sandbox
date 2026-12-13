#include "elf_android_rela.h"

#include <cstring>

namespace modlab::nativeio {

namespace {

constexpr std::uint64_t kRelocationGroupedByInfoFlag = 1ULL;
constexpr std::uint64_t kRelocationGroupedByOffsetDeltaFlag = 2ULL;
constexpr std::uint64_t kRelocationGroupedByAddendFlag = 4ULL;
constexpr std::uint64_t kRelocationGroupHasAddendFlag = 8ULL;

class Sleb128Reader {
public:
    Sleb128Reader(const std::uint8_t* data, std::size_t size) noexcept
        : cur_(data), end_(data + size) {}

    bool ReadSigned(std::int64_t& out) noexcept {
        std::uint64_t value = 0;
        unsigned shift = 0;
        std::uint8_t byte = 0;
        while (cur_ < end_) {
            byte = *cur_++;
            value |= static_cast<std::uint64_t>(byte & 0x7FU) << shift;
            shift += 7U;
            if ((byte & 0x80U) == 0) {
                if (shift < 64U && (byte & 0x40U) != 0) {
                    value |= (~0ULL) << shift;
                }
                out = static_cast<std::int64_t>(value);
                return true;
            }
            if (shift >= 64U) return false;
        }
        return false;
    }

    bool ReadUnsigned(std::uint64_t& out) noexcept {
        std::int64_t signed_val = 0;
        if (!ReadSigned(signed_val)) return false;
        out = static_cast<std::uint64_t>(signed_val);
        return true;
    }

private:
    const std::uint8_t* cur_;
    const std::uint8_t* end_;
};

}  // namespace

void DecodeAndroidPackedRela(
    const std::uint8_t* data,
    std::size_t size,
    std::vector<Elf64_Rela>& out) noexcept {
    if (data == nullptr || size < 4U || std::memcmp(data, "APS2", 4) != 0) {
        return;
    }
    Sleb128Reader reader(data + 4, size - 4);
    std::uint64_t remaining = 0;
    std::uint64_t r_offset = 0;
    if (!reader.ReadUnsigned(remaining) || !reader.ReadUnsigned(r_offset)) {
        return;
    }
    if (remaining == 0 || remaining > 1000000ULL) {
        return;
    }
    try {
        out.reserve(out.size() + static_cast<std::size_t>(remaining));
    } catch (...) {
        return;
    }

    std::int64_t r_addend = 0;
    while (remaining > 0) {
        std::uint64_t group_size = 0;
        std::uint64_t group_flags = 0;
        if (!reader.ReadUnsigned(group_size) || !reader.ReadUnsigned(group_flags) || group_size > remaining) {
            return;
        }
        const bool grouped_by_info = (group_flags & kRelocationGroupedByInfoFlag) != 0;
        const bool grouped_by_offset_delta = (group_flags & kRelocationGroupedByOffsetDeltaFlag) != 0;
        const bool grouped_by_addend = (group_flags & kRelocationGroupedByAddendFlag) != 0;
        const bool has_addend = (group_flags & kRelocationGroupHasAddendFlag) != 0;

        std::uint64_t group_r_offset_delta = 0;
        std::uint64_t group_r_info = 0;
        if (grouped_by_offset_delta && !reader.ReadUnsigned(group_r_offset_delta)) return;
        if (grouped_by_info && !reader.ReadUnsigned(group_r_info)) return;
        if (grouped_by_addend && has_addend) {
            std::int64_t delta = 0;
            if (!reader.ReadSigned(delta)) return;
            r_addend += delta;
        }
        if (!has_addend) {
            r_addend = 0;
        }

        for (std::uint64_t i = 0; i < group_size; ++i) {
            if (grouped_by_offset_delta) {
                r_offset += group_r_offset_delta;
            } else {
                std::uint64_t delta = 0;
                if (!reader.ReadUnsigned(delta)) return;
                r_offset += delta;
            }

            std::uint64_t r_info = group_r_info;
            if (!grouped_by_info && !reader.ReadUnsigned(r_info)) return;

            if (has_addend && !grouped_by_addend) {
                std::int64_t delta = 0;
                if (!reader.ReadSigned(delta)) return;
                r_addend += delta;
            }

            Elf64_Rela rela = {};
            rela.r_offset = static_cast<Elf64_Addr>(r_offset);
            rela.r_info = static_cast<Elf64_Xword>(r_info);
            rela.r_addend = static_cast<Elf64_Sxword>(r_addend);
            try {
                out.push_back(rela);
            } catch (...) {
                return;
            }
        }
        remaining -= group_size;
    }
}

}  // namespace modlab::nativeio
