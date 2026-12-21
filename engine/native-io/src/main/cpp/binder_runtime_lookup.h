#pragma once

#include <jni.h>

#include <cstdint>

namespace modlab::nativeio {

using LoopbackUnparcelPredicate = bool (*)() noexcept;

/**
 * Scans `libandroid_runtime.so`'s `JNINativeMethod` tables for a registered JNI entry matching
 * [method_name] and whose signature starts with [sig_prefix] and contains [sig_contains].
 */
std::uintptr_t FindAndroidRuntimeJniMethod(
    const char* method_name,
    const char* sig_prefix,
    const char* sig_contains) noexcept;

/**
 * Best-effort `RegisterNatives` hook on `android.os.Binder#isDirectlyHandlingTransactionNative()Z`
 * (falling back to `isDirectlyHandlingTransaction()Z` if native) so Android 15-17+
 * `AttributionSource.<init>(Parcel)` succeeds during local `IXxx$Stub.onTransact` unparceling.
 */
bool InstallBinderHandlingTransactionHook(
    JNIEnv* env,
    LoopbackUnparcelPredicate is_loopback_unparcel) noexcept;

}  // namespace modlab::nativeio
