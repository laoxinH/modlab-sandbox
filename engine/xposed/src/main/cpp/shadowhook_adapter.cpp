#include "shadowhook_adapter.h"

#include <android/log.h>
#include <shadowhook.h>

namespace modlab::xposed {

namespace {
constexpr const char* kLogTag = "ModLabShadowHook";
}

bool ShadowHookAdapter::Initialize(bool debug) noexcept {
    if (initialized_.load(std::memory_order_acquire)) {
        return true;
    }
    std::lock_guard<std::mutex> lock(mutex_);
    if (initialized_.load(std::memory_order_relaxed)) {
        return true;
    }

    const int err = shadowhook_init(SHADOWHOOK_MODE_SHARED, debug);
    if (err != SHADOWHOOK_ERRNO_OK) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "shadowhook_init failed: errno=%d", err);
        return false;
    }

    initialized_.store(true, std::memory_order_release);
    __android_log_print(ANDROID_LOG_INFO, kLogTag, "ShadowHook initialized (mode=%d)",
                        static_cast<int>(shadowhook_get_mode()));
    return true;
}

void* ShadowHookAdapter::Hook(void* target, void* replacement) noexcept {
    if (target == nullptr || replacement == nullptr) {
        return nullptr;
    }
    if (!Initialize(false)) {
        return nullptr;
    }

    void* original = nullptr;
    void* stub = shadowhook_hook_func_addr(target, replacement, &original);
    if (stub == nullptr || original == nullptr) {
        const int err = shadowhook_get_errno();
        __android_log_print(ANDROID_LOG_ERROR, kLogTag,
                            "shadowhook_hook_func_addr failed for %p: errno=%d", target, err);
        if (stub != nullptr) {
            shadowhook_unhook(stub);
        }
        return nullptr;
    }

    std::lock_guard<std::mutex> lock(mutex_);
    target_to_stub_[target] = stub;
    return original;
}

bool ShadowHookAdapter::Unhook(void* target) noexcept {
    if (target == nullptr) {
        return false;
    }

    void* stub = nullptr;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        const auto it = target_to_stub_.find(target);
        if (it == target_to_stub_.end()) {
            return false;
        }
        stub = it->second;
        target_to_stub_.erase(it);
    }

    const int rc = shadowhook_unhook(stub);
    if (rc != SHADOWHOOK_ERRNO_OK) {
        __android_log_print(ANDROID_LOG_WARN, kLogTag, "shadowhook_unhook failed for %p: rc=%d",
                            target, rc);
        return false;
    }
    return true;
}

}  // namespace modlab::xposed
