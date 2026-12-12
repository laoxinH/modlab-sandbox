#pragma once

#include <cstdint>
#include <string_view>

namespace modlab::nativeio {

using PltHookHandle = void*;

/**
 * RAII call-frame guard for PLT hook callbacks.
 *
 * Keeps POSIX IO interceptors completely agnostic of backend-specific stack cleanup
 * semantics (e.g., ByteHook stack frames vs. direct trampoline calls in LSPlt).
 */
class PltCallScope final {
public:
    explicit PltCallScope(void* return_address) noexcept;
    ~PltCallScope() noexcept;

    PltCallScope(const PltCallScope&) = delete;
    PltCallScope& operator=(const PltCallScope&) = delete;

private:
    void* return_address_;
};

/**
 * Thin PLT/GOT hooking backend contract.
 *
 * Upper-layer POSIX IO path-redirection rules MUST only depend on this interface
 * and MUST NEVER include bytehook.h or lsplt.hpp directly.
 */
class PltHookBackend {
public:
    virtual ~PltHookBackend() = default;

    /** Returns the active backend identifier (e.g., "BYTEHOOK" or "LSPLT"). */
    virtual std::string_view BackendName() const noexcept = 0;

    /** Initializes the underlying PLT hook runtime. Returns 0 on success, negative error code otherwise. */
    virtual int Initialize(bool debug) noexcept = 0;

    /**
     * Registers a process-wide PLT/GOT hook for [symbol_name] across loaded libraries.
     *
     * @param symbol_name Target POSIX symbol (e.g., "openat", "faccessat").
     * @param replacement Callback function pointer matching the target signature.
     * @param out_original Optional slot populated with the original symbol pointer when supported.
     * @return Opaque handle on success, nullptr on failure.
     */
    virtual PltHookHandle RegisterSymbolHook(
        const char* symbol_name,
        void* replacement,
        void** out_original) noexcept = 0;

    /** Unregisters a previously registered hook handle. Returns 0 on success. */
    virtual int UnregisterHook(PltHookHandle handle) noexcept = 0;

    /**
     * Triggers a PLT refresh for newly dlopen'd shared objects.
     * - ByteHookBackend (AUTOMATIC mode): no-op (tracks dlopen automatically).
     * - LspltBackend (Phase 2): triggers lsplt::CommitHook() after linker dlopen notifications.
     */
    virtual int RefreshLoadedLibraries() noexcept = 0;

    /** Resolves the next/original function pointer for the currently executing hook callback. */
    virtual void* ResolveOriginal(void* current_callback) const noexcept = 0;
};

/** Returns the compile-time selected singleton PLT hook backend. */
PltHookBackend& GetPltHookBackend() noexcept;

/** Invokes the previous/original target function from inside a backend-agnostic POSIX callback. */
template <typename Fn, typename... Args>
inline auto CallOriginal(Fn current_callback, Args&&... args) {
    auto* original = reinterpret_cast<Fn>(
        GetPltHookBackend().ResolveOriginal(reinterpret_cast<void*>(current_callback)));
    return original(static_cast<Args&&>(args)...);
}

}  // namespace modlab::nativeio
