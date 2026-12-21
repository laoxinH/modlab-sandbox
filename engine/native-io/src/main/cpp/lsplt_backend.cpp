#include "dl_stealth_hooks.h"
#include "dlopen_plt_monitor.h"
#include "elf_got_patcher.h"
#include "nativeloader_ns_hook.h"
#include "plt_hook_backend.h"

#include <android/log.h>
#include <array>
#include <atomic>
#include <dlfcn.h>
#include <mutex>
#include <vector>

namespace modlab::nativeio {

namespace {

constexpr const char* kLogTag = "ModLabPltLsplt";
constexpr std::size_t kMaxHookRecords = 64;

thread_local bool g_in_refresh = false;

class ScopedBoolGuard final {
public:
    explicit ScopedBoolGuard(bool& flag) noexcept : flag_(flag), previous_(flag) {
        flag_ = true;
    }
    ~ScopedBoolGuard() noexcept {
        flag_ = previous_;
    }

    ScopedBoolGuard(const ScopedBoolGuard&) = delete;
    ScopedBoolGuard& operator=(const ScopedBoolGuard&) = delete;

private:
    bool& flag_;
    bool previous_;
};

}  // namespace

PltCallScope::PltCallScope(void* return_address) noexcept : return_address_(return_address) {}

PltCallScope::~PltCallScope() noexcept {
    (void)return_address_;
}

class LspltBackend final : public PltHookBackend {
public:
    std::string_view BackendName() const noexcept override {
        return "LSPLT";
    }

    int Initialize(bool debug) noexcept override {
        std::lock_guard<std::recursive_mutex> lock(mutex_);
        debug_ = debug;
        if (initialized_.load(std::memory_order_acquire)) {
            return 0;
        }
        dlopen_monitor_.Install(patcher_, &OnDynamicLibraryLoaded);
        initialized_.store(true, std::memory_order_release);
        __android_log_print(
            ANDROID_LOG_INFO,
            kLogTag,
            "Static LSPLT backend initialized (debug=%s, zero external hook .so)",
            debug ? "true" : "false");
        return 0;
    }

    PltHookHandle RegisterSymbolHook(
        const char* symbol_name,
        void* replacement,
        void** out_original) noexcept override {
        if (out_original != nullptr) {
            *out_original = nullptr;
        }
        if (symbol_name == nullptr || replacement == nullptr) {
            return nullptr;
        }

        std::lock_guard<std::recursive_mutex> lock(mutex_);
        void* resolved_orig = dlsym(RTLD_DEFAULT, symbol_name);
        if (resolved_orig == nullptr) {
            resolved_orig = dlsym(RTLD_NEXT, symbol_name);
        }
        if (out_original != nullptr) {
            *out_original = resolved_orig;
        }

        const std::size_t current_count = record_count_.load(std::memory_order_acquire);
        for (std::size_t i = 0; i < current_count; ++i) {
            if (records_[i].replacement.load(std::memory_order_acquire) == replacement) {
                records_[i].symbol_name = symbol_name;
                if (resolved_orig != nullptr) {
                    records_[i].original.store(resolved_orig, std::memory_order_release);
                }
                records_[i].active.store(true, std::memory_order_release);
                return &records_[i];
            }
        }

        if (current_count >= kMaxHookRecords) {
            __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Hook table capacity (%zu) exceeded", kMaxHookRecords);
            return nullptr;
        }

        HookRecord& slot = records_[current_count];
        slot.symbol_name = symbol_name;
        slot.original.store(resolved_orig, std::memory_order_release);
        slot.replacement.store(replacement, std::memory_order_release);
        slot.active.store(true, std::memory_order_release);
        record_count_.store(current_count + 1, std::memory_order_release);
        return &slot;
    }

    int UnregisterHook(PltHookHandle handle) noexcept override {
        if (handle == nullptr) {
            return 0;
        }
        std::lock_guard<std::recursive_mutex> lock(mutex_);
        const std::size_t count = record_count_.load(std::memory_order_acquire);
        auto* target = static_cast<HookRecord*>(handle);
        if (count == 0 || target < records_.data() || target >= records_.data() + count) {
            return -1;
        }
        target->active.store(false, std::memory_order_release);
        void* replacement = target->replacement.load(std::memory_order_acquire);
        const int restored = patcher_.RestoreSlotsForReplacement(replacement);
        if (debug_) {
            __android_log_print(
                ANDROID_LOG_DEBUG,
                kLogTag,
                "Unregistered symbol=%s restored=%d slots",
                target->symbol_name != nullptr ? target->symbol_name : "<null>",
                restored);
        }
        return 0;
    }

    int RefreshLoadedLibraries() noexcept override {
        return RefreshInternal(false);
    }

    void RefreshNewLibraries() noexcept {
        RefreshInternal(true);
    }

    void* ResolveOriginal(void* current_callback) const noexcept override {
        if (current_callback == nullptr) {
            return nullptr;
        }
        const std::size_t count = record_count_.load(std::memory_order_acquire);
        for (std::size_t i = 0; i < count; ++i) {
            if (records_[i].replacement.load(std::memory_order_acquire) == current_callback) {
                return records_[i].original.load(std::memory_order_acquire);
            }
        }
        return nullptr;
    }

    static LspltBackend& Instance() noexcept {
        static LspltBackend instance;
        return instance;
    }

private:
    struct HookRecord {
        const char* symbol_name = nullptr;
        std::atomic<void*> replacement{nullptr};
        std::atomic<void*> original{nullptr};
        std::atomic<bool> active{false};
    };

    static void OnDynamicLibraryLoaded() noexcept {
        Instance().RefreshNewLibraries();
    }

    int RefreshInternal(bool incremental) noexcept {
        if (g_in_refresh) {
            return 0;
        }
        ScopedBoolGuard guard(g_in_refresh);
        std::lock_guard<std::recursive_mutex> lock(mutex_);

        std::vector<GotHookEntry> entries;
        const std::size_t count = record_count_.load(std::memory_order_acquire);
        try {
            entries.reserve(count + 6);
            for (std::size_t i = 0; i < count; ++i) {
                if (records_[i].active.load(std::memory_order_acquire)) {
                    entries.push_back(GotHookEntry{
                        records_[i].symbol_name,
                        records_[i].replacement.load(std::memory_order_acquire),
                        &records_[i].original,
                    });
                }
            }
        } catch (...) {
            return -12;
        }

        dlopen_monitor_.AppendMonitorEntries(entries);
        AppendDlStealthHookEntries(entries);
        AppendNativeLoaderNsHookEntries(entries);
        if (entries.empty()) {
            return 0;
        }
        if (incremental) {
            patcher_.PatchNewLibraries(entries);
        } else {
            patcher_.PatchLoadedLibraries(entries);
        }
        return 0;
    }

    mutable std::recursive_mutex mutex_;
    ElfGotPatcher patcher_;
    DlopenPltMonitor dlopen_monitor_;
    std::array<HookRecord, kMaxHookRecords> records_{};
    std::atomic<std::size_t> record_count_{0};
    std::atomic<bool> initialized_{false};
    bool debug_ = false;
};

PltHookBackend& GetPltHookBackend() noexcept {
    return LspltBackend::Instance();
}

}  // namespace modlab::nativeio
