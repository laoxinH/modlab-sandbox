#pragma once

#include <cstdint>
#include <linux/filter.h>
#include <vector>

namespace modlab::nativeio {

struct SeccompPcRange {
    std::uint64_t start = 0;
    std::uint64_t end = 0;
};

/** Collects executable PC ranges exempt from SIGSYS trapping (trampoline, libc, libmodlab_io, linker64, vdso). */
std::vector<SeccompPcRange> CollectSeccompAllowlistRanges();

/** Builds the ARM64 seccomp-bpf filter program trapping watched path & /proc syscalls outside allowlisted PCs. */
std::vector<sock_filter> BuildArm64SeccompProgram(const std::vector<SeccompPcRange>& allow_ranges);

}  // namespace modlab::nativeio
