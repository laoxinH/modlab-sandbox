#include "inline_hook_engine.h"

#include <android/log.h>
#include <sys/mman.h>
#include <unistd.h>

#include <cstring>

namespace modlab::xposed {

namespace {

constexpr const char* kLogTag = "ModLabInlineHook";

#if defined(__aarch64__)
constexpr uint32_t kInsnLdrX17Lit8 = 0x58000051U;  // ldr x17, #8
constexpr uint32_t kInsnBrX17 = 0xD61F0220U;       // br x17
constexpr uint32_t kInsnBlrX17 = 0xD63F0220U;      // blr x17

int64_t SignExtend(uint64_t value, unsigned bits) noexcept {
    const unsigned shift = 64U - bits;
    return static_cast<int64_t>(value << shift) >> shift;
}

void EmitU32(uint8_t*& cursor, uint32_t insn) noexcept {
    std::memcpy(cursor, &insn, sizeof(insn));
    cursor += sizeof(insn);
}

void EmitU64(uint8_t*& cursor, uint64_t value) noexcept {
    std::memcpy(cursor, &value, sizeof(value));
    cursor += sizeof(value);
}

void EmitAbsoluteJump(uint8_t*& cursor, uint64_t target_addr) noexcept {
    EmitU32(cursor, kInsnLdrX17Lit8);
    EmitU32(cursor, kInsnBrX17);
    EmitU64(cursor, target_addr);
}

void EmitLoadImm64(uint8_t*& cursor, uint32_t reg, uint64_t imm) noexcept {
    const uint32_t rd = reg & 0x1FU;
    const uint32_t movz = 0xD2800000U | (static_cast<uint32_t>(imm & 0xFFFFU) << 5U) | rd;
    const uint32_t movk16 = 0xF2A00000U | (static_cast<uint32_t>((imm >> 16U) & 0xFFFFU) << 5U) | rd;
    const uint32_t movk32 = 0xF2C00000U | (static_cast<uint32_t>((imm >> 32U) & 0xFFFFU) << 5U) | rd;
    const uint32_t movk48 = 0xF2E00000U | (static_cast<uint32_t>((imm >> 48U) & 0xFFFFU) << 5U) | rd;
    EmitU32(cursor, movz);
    EmitU32(cursor, movk16);
    EmitU32(cursor, movk32);
    EmitU32(cursor, movk48);
}

bool RelocateInstruction(uint32_t insn, uint64_t pc, uint8_t*& cursor) noexcept {
    // ADRP Xd, #imm
    if ((insn & 0x9F000000U) == 0x90000000U) {
        const uint64_t immlo = (insn >> 29U) & 0x3U;
        const uint64_t immhi = (insn >> 5U) & 0x7FFFFU;
        const int64_t offset = SignExtend((immhi << 2U) | immlo, 21U) * 4096LL;
        const uint64_t target = (pc & ~0xFFFULL) + static_cast<uint64_t>(offset);
        EmitLoadImm64(cursor, insn & 0x1FU, target);
        return true;
    }
    // ADR Xd, #imm
    if ((insn & 0x9F000000U) == 0x10000000U) {
        const uint64_t immlo = (insn >> 29U) & 0x3U;
        const uint64_t immhi = (insn >> 5U) & 0x7FFFFU;
        const int64_t offset = SignExtend((immhi << 2U) | immlo, 21U);
        const uint64_t target = pc + static_cast<uint64_t>(offset);
        EmitLoadImm64(cursor, insn & 0x1FU, target);
        return true;
    }
    // B #imm26
    if ((insn & 0xFC000000U) == 0x14000000U) {
        const int64_t offset = SignExtend(insn & 0x03FFFFFFU, 26U) * 4LL;
        EmitAbsoluteJump(cursor, pc + static_cast<uint64_t>(offset));
        return true;
    }
    // BL #imm26
    if ((insn & 0xFC000000U) == 0x94000000U) {
        const int64_t offset = SignExtend(insn & 0x03FFFFFFU, 26U) * 4LL;
        const uint64_t target = pc + static_cast<uint64_t>(offset);
        EmitLoadImm64(cursor, 17U, target);
        EmitU32(cursor, kInsnBlrX17);
        return true;
    }
    // Reject unsupported PC-relative conditional branches or literal loads in the 16-byte prologue.
    const bool is_cond_branch = (insn & 0xFF000010U) == 0x54000000U;
    const bool is_cbz = (insn & 0x7E000000U) == 0x34000000U;
    const bool is_tbz = (insn & 0x7E000000U) == 0x36000000U;
    const bool is_ldr_lit = (insn & 0x3B000000U) == 0x18000000U;
    if (is_cond_branch || is_cbz || is_tbz || is_ldr_lit) {
        return false;
    }
    EmitU32(cursor, insn);
    return true;
}

bool BuildTrampoline(const uint8_t* original, uint64_t target_pc, uint8_t* slot,
                     size_t slot_capacity) noexcept {
    uint8_t* cursor = slot;
    for (size_t i = 0; i < 4; ++i) {
        uint32_t insn = 0;
        std::memcpy(&insn, original + i * sizeof(uint32_t), sizeof(uint32_t));
        if (!RelocateInstruction(insn, target_pc + i * sizeof(uint32_t), cursor)) {
            return false;
        }
    }
    EmitAbsoluteJump(cursor, target_pc + 16U);
    return static_cast<size_t>(cursor - slot) <= slot_capacity;
}
#endif

size_t QueryPageSize() noexcept {
    const long page = sysconf(_SC_PAGESIZE);
    return page > 0 ? static_cast<size_t>(page) : 16384U;
}

}  // namespace

InlineHookEngine::~InlineHookEngine() noexcept {
    std::lock_guard<std::mutex> lock(mutex_);
    for (const auto& page : pages_) {
        if (page.base != nullptr) {
            munmap(page.base, page.size);
        }
    }
    pages_.clear();
    hooks_.clear();
}

bool InlineHookEngine::SetPageProtection(void* addr, size_t length, int prot,
                                         size_t page_size) noexcept {
    const uintptr_t start = reinterpret_cast<uintptr_t>(addr) & ~(page_size - 1U);
    const uintptr_t end =
        (reinterpret_cast<uintptr_t>(addr) + length + page_size - 1U) & ~(page_size - 1U);
    return mprotect(reinterpret_cast<void*>(start), end - start, prot) == 0;
}

void* InlineHookEngine::AllocateTrampolineSlotLocked(size_t page_size) noexcept {
    for (auto& page : pages_) {
        if (page.used + kTrampolineSlotSize <= page.size) {
            void* slot = page.base + page.used;
            page.used += kTrampolineSlotSize;
            return slot;
        }
    }
    void* mapped = mmap(nullptr, page_size, PROT_READ | PROT_EXEC, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (mapped == MAP_FAILED) {
        return nullptr;
    }
    auto* base = static_cast<uint8_t*>(mapped);
    pages_.push_back(TrampolinePage{.base = base, .size = page_size, .used = kTrampolineSlotSize});
    return base;
}

void* InlineHookEngine::Hook(void* target, void* hooker) noexcept {
#if !defined(__aarch64__)
    (void)target;
    (void)hooker;
    __android_log_print(ANDROID_LOG_ERROR, kLogTag, "InlineHookEngine only supports arm64-v8a");
    return nullptr;
#else
    if (target == nullptr || hooker == nullptr) {
        return nullptr;
    }
    try {
        std::lock_guard<std::mutex> lock(mutex_);
        if (auto it = hooks_.find(target); it != hooks_.end()) {
            return it->second.trampoline;
        }

        HookRecord record{};
        std::memcpy(record.original_bytes.data(), target, kDetourSize);

        std::array<uint8_t, kTrampolineSlotSize> trampoline_buf{};
        if (!BuildTrampoline(record.original_bytes.data(), reinterpret_cast<uint64_t>(target),
                             trampoline_buf.data(), trampoline_buf.size())) {
            __android_log_print(ANDROID_LOG_ERROR, kLogTag,
                                "Unsupported PC-relative instruction in target prologue %p", target);
            return nullptr;
        }

        const size_t page_size = QueryPageSize();
        void* slot = AllocateTrampolineSlotLocked(page_size);
        if (slot == nullptr) {
            return nullptr;
        }
        record.trampoline = slot;

        if (!SetPageProtection(slot, kTrampolineSlotSize, PROT_READ | PROT_WRITE | PROT_EXEC,
                               page_size)) {
            return nullptr;
        }
        std::memcpy(slot, trampoline_buf.data(), trampoline_buf.size());
        __builtin___clear_cache(static_cast<char*>(slot),
                                static_cast<char*>(slot) + kTrampolineSlotSize);
        const bool restored_rx =
            SetPageProtection(slot, kTrampolineSlotSize, PROT_READ | PROT_EXEC, page_size);
        if (!restored_rx) {
            return nullptr;
        }

        if (!SetPageProtection(target, kDetourSize, PROT_READ | PROT_WRITE | PROT_EXEC, page_size)) {
            return nullptr;
        }
        auto* target_cursor = static_cast<uint8_t*>(target);
        EmitAbsoluteJump(target_cursor, reinterpret_cast<uint64_t>(hooker));
        __builtin___clear_cache(static_cast<char*>(target),
                                static_cast<char*>(target) + kDetourSize);
        SetPageProtection(target, kDetourSize, PROT_READ | PROT_EXEC, page_size);

        hooks_.emplace(target, record);
        return slot;
    } catch (...) {
        return nullptr;
    }
#endif
}

bool InlineHookEngine::Unhook(void* target) noexcept {
#if !defined(__aarch64__)
    (void)target;
    return false;
#else
    if (target == nullptr) {
        return false;
    }
    try {
        std::lock_guard<std::mutex> lock(mutex_);
        auto it = hooks_.find(target);
        if (it == hooks_.end()) {
            return false;
        }
        const size_t page_size = QueryPageSize();
        if (!SetPageProtection(target, kDetourSize, PROT_READ | PROT_WRITE | PROT_EXEC, page_size)) {
            return false;
        }
        std::memcpy(target, it->second.original_bytes.data(), kDetourSize);
        __builtin___clear_cache(static_cast<char*>(target),
                                static_cast<char*>(target) + kDetourSize);
        SetPageProtection(target, kDetourSize, PROT_READ | PROT_EXEC, page_size);
        hooks_.erase(it);
        return true;
    } catch (...) {
        return false;
    }
#endif
}

}  // namespace modlab::xposed
