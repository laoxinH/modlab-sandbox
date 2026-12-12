#pragma once

#include <atomic>
#include <mutex>
#include <unordered_map>

namespace modlab::xposed {

/**
 * Production inline hook adapter backed by ByteDance ShadowHook (Prefab).
 *
 * Replaces fragile hand-rolled AArch64 instruction rewriting with full support for
 * PC-relative loads, conditional branches, ARMv8.5+ PAC/BTI, atomic patching, and 16KB pages.
 */
class ShadowHookAdapter final {
public:
    ShadowHookAdapter() = default;
    ~ShadowHookAdapter() = default;

    ShadowHookAdapter(const ShadowHookAdapter&) = delete;
    ShadowHookAdapter& operator=(const ShadowHookAdapter&) = delete;

    /** Ensures ShadowHook runtime is initialized (idempotent and safe alongside ByteHook). */
    bool Initialize(bool debug = false) noexcept;

    /**
     * Hooks [target] with [replacement] and returns the callable backup trampoline pointer.
     * Returns nullptr on failure.
     */
    void* Hook(void* target, void* replacement) noexcept;

    /** Unhooks a previously hooked [target] function address. */
    bool Unhook(void* target) noexcept;

private:
    std::atomic<bool> initialized_{false};
    std::mutex mutex_;
    std::unordered_map<void*, void*> target_to_stub_;
};

}  // namespace modlab::xposed
