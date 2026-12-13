#pragma once

#include <cstdint>
#include <string>
#include <string_view>

namespace modlab::nativeio {

struct SeccompStats {
    bool installed = false;
    std::uint64_t trap_count = 0;
    std::uint64_t redirect_count = 0;
    std::uint64_t proc_virtualized_count = 0;
    std::uint32_t allowlist_range_count = 0;
};

/**
 * Per-process optional ARM64 seccomp-bpf + async-signal-safe SIGSYS interceptor.
 *
 * Strictly opt-in (disabled by default). When enabled for a hardened guest app,
 * intercepts raw `svc #0` path and `/proc` syscalls originating outside libc/linker/trampoline
 * and routes them through the immutable flat PathRedirector + ProcVirtualizer snapshot.
 */
class SeccompSyscallHook final {
public:
    SeccompSyscallHook() noexcept = default;
    SeccompSyscallHook(const SeccompSyscallHook&) = delete;
    SeccompSyscallHook& operator=(const SeccompSyscallHook&) = delete;

    /** Publishes snapshot, registers SIGSYS handler, and installs seccomp-bpf filter. */
    int Install(std::string_view guest_cmdline, bool debug) noexcept;

    /** Refreshes the immutable flat snapshot without re-installing BPF. */
    int RefreshSnapshot(std::string_view guest_cmdline) noexcept;

    bool IsInstalled() const noexcept;
    SeccompStats GetStats() const noexcept;

    /** Formats recent lock-free trapped raw syscall records for diagnostics logging. */
    std::string DumpRecentEvents() const;
};

SeccompSyscallHook& GetSeccompSyscallHook() noexcept;

}  // namespace modlab::nativeio
