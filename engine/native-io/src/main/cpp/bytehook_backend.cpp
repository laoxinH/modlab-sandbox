#include "plt_hook_backend.h"

#include <android/log.h>
#include <bytehook.h>

namespace modlab::nativeio {

namespace {
constexpr const char* kLogTag = "ModLabPltByteHook";
constexpr const char* kSelfLibraryPattern = ".*libmodlab_io\\.so$";
}  // namespace

PltCallScope::PltCallScope(void* return_address) noexcept : return_address_(return_address) {}

PltCallScope::~PltCallScope() noexcept {
    if (BYTEHOOK_MODE_AUTOMATIC == bytehook_get_mode()) {
        bytehook_pop_stack(return_address_);
    }
}

class ByteHookBackend final : public PltHookBackend {
public:
    std::string_view BackendName() const noexcept override {
        return "BYTEHOOK";
    }

    int Initialize(bool debug) noexcept override {
        const int status = bytehook_init(BYTEHOOK_MODE_AUTOMATIC, debug);
        if (status == BYTEHOOK_STATUS_CODE_OK) {
            bytehook_add_ignore(kSelfLibraryPattern);
        }
        __android_log_print(ANDROID_LOG_INFO, kLogTag, "bytehook_init(AUTOMATIC) status=%d", status);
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
        return bytehook_hook_all(nullptr, symbol_name, replacement, nullptr, nullptr);
    }

    int UnregisterHook(PltHookHandle handle) noexcept override {
        if (handle == nullptr) {
            return 0;
        }
        const int status = bytehook_unhook(static_cast<bytehook_stub_t>(handle));
        return status == BYTEHOOK_STATUS_CODE_OK ? 0 : -status;
    }

    int RefreshLoadedLibraries() noexcept override {
        // ByteHook AUTOMATIC mode tracks dlopen/android_dlopen_ext internally.
        return 0;
    }

    void* ResolveOriginal(void* current_callback) const noexcept override {
        return bytehook_get_prev_func(current_callback);
    }
};

PltHookBackend& GetPltHookBackend() noexcept {
    static ByteHookBackend instance;
    return instance;
}

}  // namespace modlab::nativeio
