#include "plt_hook_backend.h"

#include <android/log.h>
#include <cerrno>

namespace modlab::nativeio {

namespace {
constexpr const char* kLogTag = "ModLabPltLsplt";
}  // namespace

/**
 * Phase 2 Anti-Detection PltHookBackend placeholder (LSPlt + custom linker dlopen observer).
 *
 * Design notes for Phase 2 migration (zero changes required in POSIX IO rules or Trie):
 * 1. Link LSPlt statically into libmodlab_io.so so neither libbytehook.so nor libshadowhook.so
 *    appears in /proc/self/maps.
 * 2. In Initialize(): scan /proc/self/maps via lsplt::MapInfo::Scan() and hook linker
 *    dlopen / android_dlopen_ext to trigger thread-safe RefreshLoadedLibraries() upon new DSO load.
 * 3. In RegisterSymbolHook(): record (symbol_name, replacement, out_original) in an atomic
 *    registration table and invoke lsplt::RegisterHook() + lsplt::CommitHook().
 * 4. In ResolveOriginal(): return the stored backup pointer for the current callback.
 */
PltCallScope::PltCallScope(void* return_address) noexcept : return_address_(return_address) {}

PltCallScope::~PltCallScope() noexcept {
    (void)return_address_;
}

class LspltBackend final : public PltHookBackend {
public:
    std::string_view BackendName() const noexcept override {
        return "LSPLT";
    }

    int Initialize(bool /*debug*/) noexcept override {
        __android_log_print(
            ANDROID_LOG_WARN,
            kLogTag,
            "LSPlt backend is reserved for Phase 2 anti-detection; build with -DMODLAB_PLT_BACKEND=BYTEHOOK for Phase "
            "1.");
        return -ENOSYS;
    }

    PltHookHandle RegisterSymbolHook(
        const char* /*symbol_name*/,
        void* /*replacement*/,
        void** out_original) noexcept override {
        if (out_original != nullptr) {
            *out_original = nullptr;
        }
        return nullptr;
    }

    int UnregisterHook(PltHookHandle handle) noexcept override {
        return handle == nullptr ? 0 : -ENOSYS;
    }

    int RefreshLoadedLibraries() noexcept override {
        return -ENOSYS;
    }

    void* ResolveOriginal(void* /*current_callback*/) const noexcept override {
        return nullptr;
    }
};

PltHookBackend& GetPltHookBackend() noexcept {
    static LspltBackend instance;
    return instance;
}

}  // namespace modlab::nativeio
