#pragma once

#include <cstdint>
#include <linux/filter.h>
#include <signal.h>
#include <vector>

namespace modlab::nativeio {

struct SeccompPcRange {
    std::uint64_t start = 0;
    std::uint64_t end = 0;
};

using SeccompSpecialSigsysFn = bool (*)(int, siginfo_t*, void*);
using SeccompFallbackSigsysFn = void (*)(int, siginfo_t*, void*);

/** Collects executable PC ranges exempt from SIGSYS trapping (trampoline, libc, libmodlab_io, linker64, vdso). */
std::vector<SeccompPcRange> CollectSeccompAllowlistRanges();

/** Builds the ARM64 seccomp-bpf filter program trapping watched path & /proc syscalls outside allowlisted PCs. */
std::vector<sock_filter> BuildArm64SeccompProgram(
    const std::vector<SeccompPcRange>& allow_ranges,
    bool trap_isolated_uid = false);

/**
 * Installs the SIGSYS handler using ART's libsigchain AddSpecialSignalHandlerFn when available
 * (immune to subsequent guest crash-reporter sigaction(SIGSYS, ...) overrides), falling back
 * to POSIX sigaction(). Sets [out_used_sigchain] when registered via libsigchain.
 */
bool InstallSeccompSigsysHandler(
    SeccompSpecialSigsysFn special_fn,
    SeccompFallbackSigsysFn fallback_fn,
    struct sigaction* prev_out,
    bool* out_used_sigchain) noexcept;

/** Removes a previously installed SIGSYS handler on seccomp install rollback. */
void UninstallSeccompSigsysHandler(
    SeccompSpecialSigsysFn special_fn,
    const struct sigaction* prev,
    bool used_sigchain) noexcept;

}  // namespace modlab::nativeio
