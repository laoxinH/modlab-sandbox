#pragma once

#include <cstdint>

namespace modlab::nativeio {

struct NativeCrashContextConfig {
    const char* logs_dir = nullptr;
    const char* package_name = nullptr;
    const char* version_name = nullptr;
    int64_t version_code = 0;
    int32_t user_id = 0;
    int32_t slot_index = 0;
    const char* process_name = nullptr;
};

/**
 * Installs an async-signal-safe fatal native signal recorder (`SIGSEGV`, `SIGBUS`, `SIGABRT`,
 * `SIGILL`, `SIGFPE`, `SIGTRAP`) via standard `sigaction` with a dedicated alternate signal stack.
 *
 * Because Android's `libsigchain` chains standard `sigaction` handlers AFTER ART's internal
 * `FaultManager` special handler, managed Java NullPointerExceptions and GC barriers are never
 * falsely intercepted and incur zero runtime overhead.
 *
 * Returns 0 on success or a negative error code on invalid arguments / installation failure.
 */
int InstallNativeCrashRecorder(const NativeCrashContextConfig& config) noexcept;

bool IsNativeCrashRecorderInstalled() noexcept;

}  // namespace modlab::nativeio
