#pragma once

namespace modlab::nativeio {

/**
 * Structured negative status codes shared across C++ Native IO and Kotlin NativeIoErrorMapper.
 * 0 always indicates success; negative values represent deterministic failure categories.
 */
constexpr int kStatusOk = 0;
constexpr int kStatusNotInitialized = -1001;
constexpr int kStatusInvalidArgument = -1002;
constexpr int kStatusHookInstallFailed = -1003;
constexpr int kStatusHookUninstallFailed = -1004;
constexpr int kStatusRuleSyncFailed = -1005;
constexpr int kStatusOutOfMemory = -1006;
constexpr int kStatusBackendUnsupported = -1007;

}  // namespace modlab::nativeio
