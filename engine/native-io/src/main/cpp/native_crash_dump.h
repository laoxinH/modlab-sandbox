#pragma once

#include <signal.h>

#include <cstdint>

namespace modlab::nativeio {

struct NativeCrashMetadataStorage {
    char logs_dir[256] = {};
    char sanitized_pkg[128] = {};
    char package_name[128] = {};
    char version_name[64] = {};
    char process_name[128] = {};
    int64_t version_code = 0;
    int32_t user_id = 0;
    int32_t slot_index = 0;
};

/**
 * Writes an async-signal-safe crash dump to `<logs_dir>/native_crash_<sanitized_pkg>_<epochMs>.log`
 * using raw syscalls only (zero heap allocations, zero locks, zero libc stdio).
 */
void WriteNativeCrashDump(
    const NativeCrashMetadataStorage& meta,
    int sig,
    const siginfo_t* info,
    const void* ucontext_raw) noexcept;

}  // namespace modlab::nativeio
