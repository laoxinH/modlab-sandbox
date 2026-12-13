#include "seccomp_raw_syscall.h"

#if defined(__aarch64__)

// Emit a standalone, non-inlineable, hidden ARM64 function with exact start/end PC labels.
// Note: After `svc #0` executes, ARM64 seccomp_data.instruction_pointer points to the
// instruction immediately following `svc #0` (`ret`), which sits strictly inside
// [modlab_raw_syscall6_start, modlab_raw_syscall6_end).
__asm__(
    ".text\n"
    ".balign 16\n"
    ".global modlab_raw_syscall6\n"
    ".hidden modlab_raw_syscall6\n"
    ".global modlab_raw_syscall6_start\n"
    ".hidden modlab_raw_syscall6_start\n"
    ".global modlab_raw_syscall6_end\n"
    ".hidden modlab_raw_syscall6_end\n"
    ".type modlab_raw_syscall6, %function\n"
    "modlab_raw_syscall6:\n"
    "modlab_raw_syscall6_start:\n"
    "    mov x8, x0\n"
    "    mov x0, x1\n"
    "    mov x1, x2\n"
    "    mov x2, x3\n"
    "    mov x3, x4\n"
    "    mov x4, x5\n"
    "    mov x5, x6\n"
    "    svc #0\n"
    "    ret\n"
    "modlab_raw_syscall6_end:\n"
    ".size modlab_raw_syscall6, .-modlab_raw_syscall6\n");

#endif
