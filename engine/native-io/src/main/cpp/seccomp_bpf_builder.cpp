#include "seccomp_bpf_builder.h"

#include "seccomp_raw_syscall.h"

#include <cstddef>
#include <cstdio>
#include <fcntl.h>
#include <linux/audit.h>
#include <linux/seccomp.h>
#include <string_view>
#include <sys/syscall.h>
#include <unistd.h>

#ifndef __NR_faccessat2
#define __NR_faccessat2 439
#endif

#ifndef __NR_statx
#define __NR_statx 291
#endif

namespace modlab::nativeio {

namespace {

constexpr std::size_t kMaxAllowRanges = 16;

bool EndsWith(std::string_view s, std::string_view suffix) noexcept {
    return s.size() >= suffix.size() && s.compare(s.size() - suffix.size(), suffix.size(), suffix) == 0;
}

bool ShouldAllowlistMapPath(std::string_view path) noexcept {
    return EndsWith(path, "/libc.so") ||
        EndsWith(path, "/libmodlab_io.so") ||
        EndsWith(path, "/linker64") ||
        path == "[vdso]";
}

void EmitAllowIfPcInRange(std::vector<sock_filter>& prog, std::uint64_t start, std::uint64_t end) {
    constexpr std::uint32_t kOffPcLo = static_cast<std::uint32_t>(offsetof(struct seccomp_data, instruction_pointer));
    constexpr std::uint32_t kOffPcHi = kOffPcLo + 4U;
    const std::uint32_t s_lo = static_cast<std::uint32_t>(start & 0xFFFFFFFFULL);
    const std::uint32_t s_hi = static_cast<std::uint32_t>(start >> 32U);
    const std::uint32_t e_lo = static_cast<std::uint32_t>(end & 0xFFFFFFFFULL);
    const std::uint32_t e_hi = static_cast<std::uint32_t>(end >> 32U);

    // 11 instructions (indices 0..10); out = 11, allow = 10.
    prog.push_back(BPF_STMT(BPF_LD | BPF_W | BPF_ABS, kOffPcHi));
    prog.push_back(BPF_JUMP(BPF_JMP | BPF_JGE | BPF_K, s_hi, 0, 9));
    prog.push_back(BPF_JUMP(BPF_JMP | BPF_JGT | BPF_K, s_hi, 2, 0));
    prog.push_back(BPF_STMT(BPF_LD | BPF_W | BPF_ABS, kOffPcLo));
    prog.push_back(BPF_JUMP(BPF_JMP | BPF_JGE | BPF_K, s_lo, 0, 6));
    prog.push_back(BPF_STMT(BPF_LD | BPF_W | BPF_ABS, kOffPcHi));
    prog.push_back(BPF_JUMP(BPF_JMP | BPF_JGT | BPF_K, e_hi, 4, 0));
    prog.push_back(BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, e_hi, 0, 2));
    prog.push_back(BPF_STMT(BPF_LD | BPF_W | BPF_ABS, kOffPcLo));
    prog.push_back(BPF_JUMP(BPF_JMP | BPF_JGE | BPF_K, e_lo, 1, 0));
    prog.push_back(BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW));
}

}  // namespace

std::vector<SeccompPcRange> CollectSeccompAllowlistRanges() {
    std::vector<SeccompPcRange> ranges;
#if defined(__aarch64__)
    ranges.push_back(SeccompPcRange{
        reinterpret_cast<std::uint64_t>(modlab_raw_syscall6_start),
        reinterpret_cast<std::uint64_t>(modlab_raw_syscall6_end),
    });

    const int maps_fd = static_cast<int>(modlab_raw_syscall6(
        __NR_openat, AT_FDCWD, reinterpret_cast<long>("/proc/self/maps"), O_RDONLY | O_CLOEXEC, 0, 0, 0));
    FILE* fp = maps_fd >= 0 ? fdopen(maps_fd, "r") : nullptr;
    if (fp == nullptr) {
        if (maps_fd >= 0) {
            modlab_raw_syscall6(__NR_close, maps_fd, 0, 0, 0, 0, 0);
        }
        return ranges;
    }
    char line[1024];
    while (std::fgets(line, sizeof(line), fp) != nullptr && ranges.size() < kMaxAllowRanges) {
        unsigned long long start = 0;
        unsigned long long end = 0;
        char perms[8] = {};
        int path_offset = 0;
        if (std::sscanf(line, "%llx-%llx %7s %*x %*s %*u %n", &start, &end, perms, &path_offset) < 3) {
            continue;
        }
        if (perms[2] != 'x' || start >= end) {
            continue;
        }
        std::string_view tail(line + path_offset);
        while (!tail.empty() && (tail.back() == '\n' || tail.back() == '\r' || tail.back() == ' ')) {
            tail.remove_suffix(1);
        }
        if (ShouldAllowlistMapPath(tail)) {
            ranges.push_back(SeccompPcRange{static_cast<std::uint64_t>(start), static_cast<std::uint64_t>(end)});
        }
    }
    std::fclose(fp);
#endif
    return ranges;
}

std::vector<sock_filter> BuildArm64SeccompProgram(const std::vector<SeccompPcRange>& allow_ranges) {
    static constexpr std::uint32_t kWatchedSyscalls[] = {
        __NR_openat,
        __NR_faccessat,
        __NR_faccessat2,
        __NR_newfstatat,
        __NR_readlinkat,
        __NR_statx,
    };
    constexpr std::size_t kSyscallCount = sizeof(kWatchedSyscalls) / sizeof(kWatchedSyscalls[0]);

    std::vector<sock_filter> prog;
    prog.reserve(16 + allow_ranges.size() * 11);

    prog.push_back(BPF_STMT(BPF_LD | BPF_W | BPF_ABS, static_cast<std::uint32_t>(offsetof(struct seccomp_data, arch))));
    prog.push_back(BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, AUDIT_ARCH_AARCH64, 1, 0));
    prog.push_back(BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW));

    prog.push_back(BPF_STMT(BPF_LD | BPF_W | BPF_ABS, static_cast<std::uint32_t>(offsetof(struct seccomp_data, nr))));
    for (std::size_t i = 0; i < kSyscallCount; ++i) {
        const auto jump_to_pc_checks = static_cast<std::uint8_t>(kSyscallCount - i);
        prog.push_back(BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, kWatchedSyscalls[i], jump_to_pc_checks, 0));
    }
    prog.push_back(BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW));

    for (const auto& range : allow_ranges) {
        EmitAllowIfPcInRange(prog, range.start, range.end);
    }
    prog.push_back(BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRAP));
    return prog;
}

}  // namespace modlab::nativeio
