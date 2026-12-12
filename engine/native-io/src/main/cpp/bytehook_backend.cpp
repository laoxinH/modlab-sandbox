#include "elf_got_fallback.h"
#include "plt_hook_backend.h"

#include <android/log.h>
#include <array>
#include <atomic>
#include <bytehook.h>
#include <dlfcn.h>
#include <mutex>
#include <vector>

namespace modlab::nativeio {

namespace {

constexpr const char* kLogTag = "ModLabPltByteHook";
constexpr const char* kSelfLibraryName = "libmodlab_io.so";
constexpr std::size_t kMaxDirectEntries = 64;

std::atomic<int> g_bytehook_applied_count{0};
std::atomic<bool> g_direct_got_active{false};

void OnByteHookApplied(
    bytehook_stub_t /*task_stub*/,
    int status_code,
    const char* /*caller_path_name*/,
    const char* /*sym_name*/,
    void* /*new_func*/,
    void* /*prev_func*/,
    void* /*arg*/) {
    if (status_code == BYTEHOOK_STATUS_CODE_OK) {
        g_bytehook_applied_count.fetch_add(1, std::memory_order_relaxed);
    }
}

}  // namespace

PltCallScope::PltCallScope(void* return_address) noexcept : return_address_(return_address) {}

PltCallScope::~PltCallScope() noexcept {
    if (!g_direct_got_active.load(std::memory_order_acquire) &&
        BYTEHOOK_MODE_AUTOMATIC == bytehook_get_mode()) {
        bytehook_pop_stack(return_address_);
    }
}

class ByteHookBackend final : public PltHookBackend {
public:
    std::string_view BackendName() const noexcept override {
        return g_direct_got_active.load(std::memory_order_acquire) ? "BYTEHOOK+GOT" : "BYTEHOOK";
    }

    int Initialize(bool debug) noexcept override {
        g_bytehook_applied_count.store(0, std::memory_order_release);
        g_direct_got_active.store(false, std::memory_order_release);
        entry_count_.store(0, std::memory_order_release);
        const int status = bytehook_init(BYTEHOOK_MODE_AUTOMATIC, debug);
        if (status == BYTEHOOK_STATUS_CODE_OK) {
            bytehook_add_ignore(kSelfLibraryName);
        }
        __android_log_print(
            ANDROID_LOG_INFO,
            kLogTag,
            "bytehook_init(AUTOMATIC) status=%d ver=%s",
            status,
            bytehook_get_version());
        return status == BYTEHOOK_STATUS_CODE_OK ? 0 : -status;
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
        void* resolved_orig = dlsym(RTLD_DEFAULT, symbol_name);
        if (out_original != nullptr) {
            *out_original = resolved_orig;
        }
        {
            std::lock_guard<std::mutex> lock(entries_mutex_);
            const std::size_t idx = entry_count_.load(std::memory_order_relaxed);
            if (idx < kMaxDirectEntries) {
                direct_entries_[idx] = DirectGotEntry{symbol_name, replacement, resolved_orig};
                entry_count_.store(idx + 1, std::memory_order_release);
            }
        }
        return bytehook_hook_all(nullptr, symbol_name, replacement, &OnByteHookApplied, nullptr);
    }

    int UnregisterHook(PltHookHandle handle) noexcept override {
        if (handle == nullptr) {
            return 0;
        }
        const int status = bytehook_unhook(static_cast<bytehook_stub_t>(handle));
        return status == BYTEHOOK_STATUS_CODE_OK ? 0 : -status;
    }

    int RefreshLoadedLibraries() noexcept override {
        if (g_bytehook_applied_count.load(std::memory_order_acquire) > 0) {
            return 0;
        }
        const std::size_t count = entry_count_.load(std::memory_order_acquire);
        if (count == 0) {
            return 0;
        }
        std::vector<DirectGotEntry> snapshot(direct_entries_.begin(), direct_entries_.begin() + count);
        g_direct_got_active.store(true, std::memory_order_release);
        PatchLoadedElfsGot(snapshot);
        return 0;
    }

    void* ResolveOriginal(void* current_callback) const noexcept override {
        if (g_direct_got_active.load(std::memory_order_acquire)) {
            const std::size_t count = entry_count_.load(std::memory_order_acquire);
            for (std::size_t i = 0; i < count; ++i) {
                if (direct_entries_[i].replacement == current_callback) {
                    return direct_entries_[i].original;
                }
            }
            return nullptr;
        }
        return bytehook_get_prev_func(current_callback);
    }

private:
    mutable std::mutex entries_mutex_;
    std::array<DirectGotEntry, kMaxDirectEntries> direct_entries_{};
    std::atomic<std::size_t> entry_count_{0};
};

PltHookBackend& GetPltHookBackend() noexcept {
    static ByteHookBackend instance;
    return instance;
}

}  // namespace modlab::nativeio
