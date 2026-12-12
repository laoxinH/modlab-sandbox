#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <mutex>
#include <unordered_map>
#include <vector>

namespace modlab::xposed {

class InlineHookEngine {
public:
    InlineHookEngine() = default;
    InlineHookEngine(const InlineHookEngine&) = delete;
    InlineHookEngine& operator=(const InlineHookEngine&) = delete;

    ~InlineHookEngine() noexcept;

    [[nodiscard]] void* Hook(void* target, void* hooker) noexcept;

    [[nodiscard]] bool Unhook(void* target) noexcept;

private:
    static constexpr size_t kDetourSize = 16;
    static constexpr size_t kTrampolineSlotSize = 128;

    struct HookRecord {
        std::array<uint8_t, kDetourSize> original_bytes{};
        void* trampoline = nullptr;
    };

    struct TrampolinePage {
        uint8_t* base = nullptr;
        size_t size = 0;
        size_t used = 0;
    };

    void* AllocateTrampolineSlotLocked(size_t page_size) noexcept;
    bool SetPageProtection(void* addr, size_t length, int prot, size_t page_size) noexcept;

    std::mutex mutex_;
    std::unordered_map<void*, HookRecord> hooks_;
    std::vector<TrampolinePage> pages_;
};

}  // namespace modlab::xposed
