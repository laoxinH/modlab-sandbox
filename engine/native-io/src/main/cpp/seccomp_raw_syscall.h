#pragma once

#include <cstdint>

namespace modlab::nativeio {

#if defined(__aarch64__)
extern "C" {
/**
 * Fixed-PC ARM64 raw syscall trampoline used strictly inside the SIGSYS handler.
 *
 * Returns the raw kernel x0 result directly (non-negative value or negative -errno)
 * without touching thread-local errno or calling into libc.
 *
 * The BPF seccomp filter explicitly SECCOMP_RET_ALLOWs instruction pointers within
 * [modlab_raw_syscall6_start, modlab_raw_syscall6_end), preventing handler re-entrancy.
 */
long modlab_raw_syscall6(
    long nr,
    long a0,
    long a1,
    long a2,
    long a3,
    long a4,
    long a5) noexcept;

extern const char modlab_raw_syscall6_start[];
extern const char modlab_raw_syscall6_end[];
}
#else
inline long modlab_raw_syscall6(
    long /*nr*/,
    long /*a0*/,
    long /*a1*/,
    long /*a2*/,
    long /*a3*/,
    long /*a4*/,
    long /*a5*/) noexcept {
    return -38;  // -ENOSYS
}
#endif

}  // namespace modlab::nativeio
