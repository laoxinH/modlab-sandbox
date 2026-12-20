#pragma once

#include <jni.h>

#include <cstdint>

namespace modlab::nativeio {

/**
 * Installs the lock-free `RegisterNatives` hook on `android.os.BinderProxy#transactNative`.
 *
 * `dispatcher_class` must expose:
 * `static boolean dispatchTransact(IBinder binder, String descriptor, int code, Parcel data, Parcel reply, int flags)`.
 *
 * Non-matching transactions and passthrough calls bypass Kotlin completely with zero mutexes.
 */
int InstallBinderTransactHook(
    JNIEnv* env,
    jclass dispatcher_class,
    jobjectArray allowlist,
    jobjectArray denylist,
    bool intercept_all_except_denylist) noexcept;

/** Atomically replaces the lock-free descriptor filter snapshot without reinstalling the hook. */
int UpdateBinderLoopbackFilter(
    JNIEnv* env,
    jobjectArray allowlist,
    jobjectArray denylist,
    bool intercept_all_except_denylist) noexcept;

/** Enables or disables loopback dispatch while keeping the native trampoline installed. */
void SetBinderLoopbackEnabled(bool enabled) noexcept;

/** Returns true once `RegisterNatives` succeeded and `g_original_transact` is active. */
bool IsBinderTransactHookInstalled() noexcept;

/** Thread-local re-entry bypass for forwarding calls to real system `Stub$Proxy` instances. */
void EnterBinderPassthrough() noexcept;
void ExitBinderPassthrough() noexcept;

/** Writes [total, intercepted, fallback, passthrough] counters into `out` (length >= 4). */
void GetBinderLoopbackStats(int64_t out[4]) noexcept;

}  // namespace modlab::nativeio
