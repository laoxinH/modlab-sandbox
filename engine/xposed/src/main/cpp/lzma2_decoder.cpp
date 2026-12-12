#include "lzma2_decoder.h"

#include <algorithm>
#include <array>
#include <cstring>

namespace modlab::xposed {

namespace {

constexpr uint32_t kNumBitModelTotalBits = 11;
constexpr uint16_t kBitModelTotal = 1u << kNumBitModelTotalBits;
constexpr uint16_t kInitProb = kBitModelTotal / 2;
constexpr uint32_t kNumMoveBits = 5;
constexpr uint32_t kTopMask = 0x01000000u;
constexpr uint32_t kNumStates = 12;
constexpr uint32_t kNumPosStatesMax = 16;
constexpr uint32_t kNumLenToPosStates = 4;
constexpr uint32_t kMatchMinLen = 2;

class RangeDecoder {
public:
    bool Init(const uint8_t* data, size_t size) noexcept {
        if (size < 5 || data[0] != 0) {
            return false;
        }
        cur_ = data + 5;
        end_ = data + size;
        range_ = 0xFFFFFFFFu;
        code_ = (static_cast<uint32_t>(data[1]) << 24) | (static_cast<uint32_t>(data[2]) << 16) |
                (static_cast<uint32_t>(data[3]) << 8) | static_cast<uint32_t>(data[4]);
        corrupted_ = false;
        return true;
    }

    uint32_t DecodeBit(uint16_t& prob) noexcept {
        const uint32_t bound = (range_ >> kNumBitModelTotalBits) * prob;
        uint32_t bit = 0;
        if (code_ < bound) {
            range_ = bound;
            prob = static_cast<uint16_t>(prob + ((kBitModelTotal - prob) >> kNumMoveBits));
        } else {
            range_ -= bound;
            code_ -= bound;
            prob = static_cast<uint16_t>(prob - (prob >> kNumMoveBits));
            bit = 1;
        }
        Normalize();
        return bit;
    }

    uint32_t DecodeBitTree(uint16_t* probs, uint32_t num_bits) noexcept {
        uint32_t m = 1;
        for (uint32_t i = 0; i < num_bits; ++i) {
            m = (m << 1) | DecodeBit(probs[m]);
        }
        return m - (1u << num_bits);
    }

    uint32_t DecodeReverseBitTree(uint16_t* probs, uint32_t num_bits) noexcept {
        uint32_t m = 1;
        uint32_t symbol = 0;
        for (uint32_t i = 0; i < num_bits; ++i) {
            const uint32_t bit = DecodeBit(probs[m]);
            m = (m << 1) | bit;
            symbol |= (bit << i);
        }
        return symbol;
    }

    uint32_t DecodeDirectBits(uint32_t num_bits) noexcept {
        uint32_t result = 0;
        for (uint32_t i = 0; i < num_bits; ++i) {
            range_ >>= 1;
            const uint32_t t = (code_ - range_) >> 31;
            code_ -= range_ & (t - 1u);
            result = (result << 1) | (1u - t);
            Normalize();
        }
        return result;
    }

    [[nodiscard]] bool FinishedCleanly() const noexcept {
        return !corrupted_ && code_ == 0 && cur_ == end_;
    }

    [[nodiscard]] bool IsCorrupted() const noexcept { return corrupted_; }

private:
    void Normalize() noexcept {
        if (range_ < kTopMask) {
            if (cur_ >= end_) {
                corrupted_ = true;
                return;
            }
            range_ <<= 8;
            code_ = (code_ << 8) | (*cur_++);
        }
    }

    const uint8_t* cur_ = nullptr;
    const uint8_t* end_ = nullptr;
    uint32_t range_ = 0;
    uint32_t code_ = 0;
    bool corrupted_ = false;
};

struct LengthDecoder {
    uint16_t choice = kInitProb;
    uint16_t choice2 = kInitProb;
    std::array<std::array<uint16_t, 8>, kNumPosStatesMax> low{};
    std::array<std::array<uint16_t, 8>, kNumPosStatesMax> mid{};
    std::array<uint16_t, 256> high{};

    void Reset() noexcept {
        choice = kInitProb;
        choice2 = kInitProb;
        for (auto& row : low) row.fill(kInitProb);
        for (auto& row : mid) row.fill(kInitProb);
        high.fill(kInitProb);
    }

    uint32_t Decode(RangeDecoder& rc, uint32_t pos_state) noexcept {
        if (rc.DecodeBit(choice) == 0) {
            return rc.DecodeBitTree(low[pos_state].data(), 3);
        }
        if (rc.DecodeBit(choice2) == 0) {
            return 8u + rc.DecodeBitTree(mid[pos_state].data(), 3);
        }
        return 16u + rc.DecodeBitTree(high.data(), 8);
    }
};

struct LzmaState {
    uint32_t lc = 0;
    uint32_t lp = 0;
    uint32_t pb = 0;
    bool props_initialized = false;
    bool state_initialized = false;
    size_t dict_start = 0;

    uint32_t state = 0;
    std::array<uint32_t, 4> rep{0, 0, 0, 0};

    std::array<std::array<uint16_t, kNumPosStatesMax>, kNumStates> is_match{};
    std::array<uint16_t, kNumStates> is_rep{};
    std::array<uint16_t, kNumStates> is_rep_g0{};
    std::array<uint16_t, kNumStates> is_rep_g1{};
    std::array<uint16_t, kNumStates> is_rep_g2{};
    std::array<std::array<uint16_t, kNumPosStatesMax>, kNumStates> is_rep0_long{};
    std::array<std::array<uint16_t, 64>, kNumLenToPosStates> pos_slot{};
    std::array<uint16_t, 115> pos_special{};
    std::array<uint16_t, 16> pos_align{};
    LengthDecoder len_dec;
    LengthDecoder rep_len_dec;
    std::vector<uint16_t> lit_probs;

    bool SetProperties(uint8_t prop_byte) noexcept {
        if (prop_byte >= 225) {
            return false;
        }
        uint32_t d = prop_byte;
        lc = d % 9;
        d /= 9;
        lp = d % 5;
        pb = d / 5;
        if (lc + lp > 4) {
            return false;
        }
        props_initialized = true;
        return true;
    }

    void ResetState() {
        state = 0;
        rep = {0, 0, 0, 0};
        for (auto& row : is_match) row.fill(kInitProb);
        is_rep.fill(kInitProb);
        is_rep_g0.fill(kInitProb);
        is_rep_g1.fill(kInitProb);
        is_rep_g2.fill(kInitProb);
        for (auto& row : is_rep0_long) row.fill(kInitProb);
        for (auto& row : pos_slot) row.fill(kInitProb);
        pos_special.fill(kInitProb);
        pos_align.fill(kInitProb);
        len_dec.Reset();
        rep_len_dec.Reset();
        lit_probs.assign(static_cast<size_t>(768u) << (lc + lp), kInitProb);
        state_initialized = true;
    }

    uint8_t DecodeLiteral(RangeDecoder& rc, const std::vector<uint8_t>& out) noexcept {
        const size_t dict_pos = out.size() - dict_start;
        const uint8_t prev_byte = dict_pos > 0 ? out.back() : 0;
        const uint32_t lit_state =
            ((static_cast<uint32_t>(dict_pos) & ((1u << lp) - 1u)) << lc) |
            (static_cast<uint32_t>(prev_byte) >> (8u - lc));
        uint16_t* probs = lit_probs.data() + static_cast<size_t>(lit_state) * 768u;

        uint32_t symbol = 1;
        if (state >= 7) {
            const size_t match_dist = static_cast<size_t>(rep[0]) + 1u;
            uint32_t match_byte = (match_dist <= dict_pos) ? out[out.size() - match_dist] : 0u;
            do {
                const uint32_t match_bit = (match_byte >> 7) & 1u;
                match_byte <<= 1;
                const uint32_t bit = rc.DecodeBit(probs[((1u + match_bit) << 8) + symbol]);
                symbol = (symbol << 1) | bit;
                if (match_bit != bit) {
                    break;
                }
            } while (symbol < 0x100u);
        }
        while (symbol < 0x100u) {
            symbol = (symbol << 1) | rc.DecodeBit(probs[symbol]);
        }
        state = (state < 4) ? 0 : (state < 10 ? state - 3 : state - 6);
        return static_cast<uint8_t>(symbol & 0xFFu);
    }

    uint32_t DecodeDistance(RangeDecoder& rc, uint32_t len) noexcept {
        const uint32_t len_state = std::min(len - kMatchMinLen, kNumLenToPosStates - 1u);
        const uint32_t slot = rc.DecodeBitTree(pos_slot[len_state].data(), 6);
        if (slot < 4) {
            return slot;
        }
        const uint32_t num_direct_bits = (slot >> 1) - 1u;
        uint32_t dist = (2u | (slot & 1u)) << num_direct_bits;
        if (slot < 14) {
            dist += rc.DecodeReverseBitTree(pos_special.data() + dist - slot, num_direct_bits);
        } else {
            dist += rc.DecodeDirectBits(num_direct_bits - 4u) << 4;
            dist += rc.DecodeReverseBitTree(pos_align.data(), 4);
        }
        return dist;
    }
};

bool DecodeLzmaChunk(LzmaState& lzma, const uint8_t* comp_data, size_t comp_size,
                     size_t uncomp_size, std::vector<uint8_t>& output) {
    RangeDecoder rc;
    if (!rc.Init(comp_data, comp_size)) {
        return false;
    }
    const size_t target_size = output.size() + uncomp_size;
    const uint32_t pos_mask = (1u << lzma.pb) - 1u;

    while (output.size() < target_size && !rc.IsCorrupted()) {
        const uint32_t pos_state = static_cast<uint32_t>(output.size() - lzma.dict_start) & pos_mask;
        if (rc.DecodeBit(lzma.is_match[lzma.state][pos_state]) == 0) {
            output.push_back(lzma.DecodeLiteral(rc, output));
            continue;
        }

        uint32_t len = 0;
        if (rc.DecodeBit(lzma.is_rep[lzma.state]) == 0) {
            len = kMatchMinLen + lzma.len_dec.Decode(rc, pos_state);
            const uint32_t dist = lzma.DecodeDistance(rc, len);
            lzma.rep[3] = lzma.rep[2];
            lzma.rep[2] = lzma.rep[1];
            lzma.rep[1] = lzma.rep[0];
            lzma.rep[0] = dist;
            lzma.state = (lzma.state < 7) ? 7 : 10;
        } else {
            if (rc.DecodeBit(lzma.is_rep_g0[lzma.state]) == 0) {
                if (rc.DecodeBit(lzma.is_rep0_long[lzma.state][pos_state]) == 0) {
                    lzma.state = (lzma.state < 7) ? 9 : 11;
                    len = 1;
                }
            } else {
                uint32_t dist = 0;
                if (rc.DecodeBit(lzma.is_rep_g1[lzma.state]) == 0) {
                    dist = lzma.rep[1];
                } else if (rc.DecodeBit(lzma.is_rep_g2[lzma.state]) == 0) {
                    dist = lzma.rep[2];
                    lzma.rep[2] = lzma.rep[1];
                } else {
                    dist = lzma.rep[3];
                    lzma.rep[3] = lzma.rep[2];
                    lzma.rep[2] = lzma.rep[1];
                }
                lzma.rep[1] = lzma.rep[0];
                lzma.rep[0] = dist;
            }
            if (len == 0) {
                len = kMatchMinLen + lzma.rep_len_dec.Decode(rc, pos_state);
                lzma.state = (lzma.state < 7) ? 8 : 11;
            }
        }

        const size_t dict_available = output.size() - lzma.dict_start;
        const size_t copy_dist = static_cast<size_t>(lzma.rep[0]) + 1u;
        if (copy_dist > dict_available || output.size() + len > target_size) {
            return false;
        }
        for (uint32_t i = 0; i < len; ++i) {
            output.push_back(output[output.size() - copy_dist]);
        }
    }
    return output.size() == target_size && rc.FinishedCleanly();
}

}  // namespace

bool DecodeLzma2Stream(const uint8_t* input, size_t input_size, size_t max_output_size,
                       size_t* bytes_consumed, std::vector<uint8_t>& output) noexcept {
    try {
        LzmaState lzma;
        lzma.dict_start = output.size();
        size_t pos = 0;

        while (pos < input_size) {
            const uint8_t ctrl = input[pos++];
            if (ctrl == 0x00) {
                if (bytes_consumed != nullptr) {
                    *bytes_consumed = pos;
                }
                return true;
            }
            if (ctrl == 0x01 || ctrl == 0x02) {
                if (pos + 2 > input_size) {
                    return false;
                }
                const size_t chunk_len =
                    ((static_cast<size_t>(input[pos]) << 8) | input[pos + 1]) + 1u;
                pos += 2;
                if (pos + chunk_len > input_size || output.size() + chunk_len > max_output_size) {
                    return false;
                }
                if (ctrl == 0x01) {
                    lzma.dict_start = output.size();
                }
                output.insert(output.end(), input + pos, input + pos + chunk_len);
                pos += chunk_len;
                continue;
            }
            if ((ctrl & 0x80u) == 0) {
                return false;
            }
            if (pos + 4 > input_size) {
                return false;
            }
            const size_t uncomp_size =
                ((static_cast<size_t>(ctrl & 0x1Fu) << 16) |
                 (static_cast<size_t>(input[pos]) << 8) | input[pos + 1]) +
                1u;
            const size_t comp_size =
                ((static_cast<size_t>(input[pos + 2]) << 8) | input[pos + 3]) + 1u;
            pos += 4;

            const uint8_t reset_mode = (ctrl >> 5) & 0x03u;
            if (reset_mode == 3) {
                lzma.dict_start = output.size();
            }
            if (reset_mode >= 2) {
                if (pos >= input_size || !lzma.SetProperties(input[pos++])) {
                    return false;
                }
                lzma.ResetState();
            } else if (reset_mode == 1) {
                if (!lzma.props_initialized) {
                    return false;
                }
                lzma.ResetState();
            } else if (!lzma.state_initialized) {
                return false;
            }

            if (pos + comp_size > input_size || output.size() + uncomp_size > max_output_size) {
                return false;
            }
            if (!DecodeLzmaChunk(lzma, input + pos, comp_size, uncomp_size, output)) {
                return false;
            }
            pos += comp_size;
        }
        return false;
    } catch (...) {
        return false;
    }
}

}  // namespace modlab::xposed
