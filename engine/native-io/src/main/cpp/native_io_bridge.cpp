#include "guest_mount_identity.h"
#include "native_io_jni_helpers.h"
#include "native_io_status.h"
#include "path_redirector.h"
#include "plt_hook_backend.h"
#include "posix_io_hooks.h"
#include "proc_virtualizer.h"
#include "seccomp_syscall_hook.h"

#include <android/log.h>
#include <jni.h>
#include <new>
#include <string>
#include <utility>
#include <vector>

namespace {

constexpr const char* kLogTag = "ModLabNativeIo";

using modlab::nativeio::jni::CopyOptionalString;
using modlab::nativeio::jni::CopyStringArray;
using modlab::nativeio::jni::CopyStringPairs;

}  // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeInit(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jboolean debug) noexcept {
    modlab::nativeio::RefreshGuestMountDevices();
    __android_log_print(
        ANDROID_LOG_INFO,
        kLogTag,
        "Guest mount identity data_dev=%llu device_data_dev=%llu external_dev=%llu",
        static_cast<unsigned long long>(
            modlab::nativeio::GuestMountDeviceForFamily(modlab::nativeio::GuestMountFamily::kData)),
        static_cast<unsigned long long>(
            modlab::nativeio::GuestMountDeviceForFamily(modlab::nativeio::GuestMountFamily::kDeviceData)),
        static_cast<unsigned long long>(
            modlab::nativeio::GuestMountDeviceForFamily(modlab::nativeio::GuestMountFamily::kExternal)));
    auto& backend = modlab::nativeio::GetPltHookBackend();
    const int status = modlab::nativeio::GetPosixIoHookManager().Initialize(debug == JNI_TRUE);
    __android_log_print(
        ANDROID_LOG_INFO,
        kLogTag,
        "NativeIo initialized with backend=%.*s status=%d",
        static_cast<int>(backend.BackendName().size()),
        backend.BackendName().data(),
        status);
    return status;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeSyncRules(
    JNIEnv* env,
    jobject /*thiz*/,
    jobjectArray source_prefixes,
    jobjectArray target_prefixes,
    jobjectArray sandbox_roots,
    jobjectArray exempt_prefixes) noexcept {
    if (env == nullptr || source_prefixes == nullptr || target_prefixes == nullptr) {
        return modlab::nativeio::kStatusInvalidArgument;
    }

    std::vector<std::string> sources;
    std::vector<std::string> targets;
    std::vector<std::string> roots;
    std::vector<std::string> exempts;

    int status = CopyStringArray(env, source_prefixes, sources);
    if (status != modlab::nativeio::kStatusOk) {
        return status;
    }
    status = CopyStringArray(env, target_prefixes, targets);
    if (status != modlab::nativeio::kStatusOk) {
        return status;
    }
    if (sources.size() != targets.size()) {
        return modlab::nativeio::kStatusInvalidArgument;
    }
    status = CopyStringArray(env, sandbox_roots, roots);
    if (status != modlab::nativeio::kStatusOk) {
        return status;
    }
    status = CopyStringArray(env, exempt_prefixes, exempts);
    if (status != modlab::nativeio::kStatusOk) {
        return status;
    }

    try {
        std::vector<modlab::nativeio::RedirectRule> rules;
        rules.reserve(sources.size());
        for (std::size_t i = 0; i < sources.size(); ++i) {
            rules.push_back(modlab::nativeio::RedirectRule{std::move(sources[i]), std::move(targets[i])});
        }
        return modlab::nativeio::GetPathRedirector().ReplaceRules(
            std::move(rules), std::move(roots), std::move(exempts));
    } catch (const std::bad_alloc&) {
        return modlab::nativeio::kStatusOutOfMemory;
    } catch (...) {
        return modlab::nativeio::kStatusRuleSyncFailed;
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeClearRules(
    JNIEnv* /*env*/,
    jobject /*thiz*/) noexcept {
    modlab::nativeio::GetPathRedirector().ClearRules();
    return modlab::nativeio::kStatusOk;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeSetInterceptionEnabled(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jboolean enabled) noexcept {
    auto& manager = modlab::nativeio::GetPosixIoHookManager();
    return enabled == JNI_TRUE ? manager.EnableInterception() : manager.DisableInterception();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeRefreshLoadedLibraries(
    JNIEnv* /*env*/,
    jobject /*thiz*/) noexcept {
    return modlab::nativeio::GetPosixIoHookManager().RefreshLoadedLibraries();
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeBackendName(
    JNIEnv* env,
    jobject /*thiz*/) noexcept {
    if (env == nullptr) {
        return nullptr;
    }
    const auto name = std::string(modlab::nativeio::GetPltHookBackend().BackendName());
    return env->NewStringUTF(name.c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeIsInitialized(
    JNIEnv* /*env*/,
    jobject /*thiz*/) noexcept {
    return modlab::nativeio::GetPosixIoHookManager().IsInitialized() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeIsInterceptionEnabled(
    JNIEnv* /*env*/,
    jobject /*thiz*/) noexcept {
    return modlab::nativeio::GetPosixIoHookManager().IsInterceptionEnabled() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeActiveHookCount(
    JNIEnv* /*env*/,
    jobject /*thiz*/) noexcept {
    return modlab::nativeio::GetPosixIoHookManager().ActiveHookCount();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeRuleCount(
    JNIEnv* /*env*/,
    jobject /*thiz*/) noexcept {
    return static_cast<jint>(modlab::nativeio::GetPathRedirector().RuleCount());
}

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeConfigureProcStealth(
    JNIEnv* env,
    jobject /*thiz*/,
    jobjectArray hide_tokens,
    jobjectArray path_rewrite_pairs,
    jobjectArray readlink_rewrite_pairs,
    jstring process_short_name,
    jstring process_cmdline,
    jstring temp_fallback_dir) noexcept {
    if (env == nullptr) {
        return modlab::nativeio::kStatusInvalidArgument;
    }

    modlab::nativeio::ProcStealthSnapshot snapshot;
    int status = CopyStringArray(env, hide_tokens, snapshot.hide_tokens);
    if (status != modlab::nativeio::kStatusOk) {
        return status;
    }
    status = CopyStringPairs(env, path_rewrite_pairs, snapshot.path_rewrites);
    if (status != modlab::nativeio::kStatusOk) {
        return status;
    }
    status = CopyStringPairs(env, readlink_rewrite_pairs, snapshot.reverse_readlink_rewrites);
    if (status != modlab::nativeio::kStatusOk) {
        return status;
    }
    status = CopyOptionalString(env, process_short_name, snapshot.process_short_name);
    if (status != modlab::nativeio::kStatusOk) {
        return status;
    }
    status = CopyOptionalString(env, process_cmdline, snapshot.process_cmdline);
    if (status != modlab::nativeio::kStatusOk) {
        return status;
    }
    status = CopyOptionalString(env, temp_fallback_dir, snapshot.temp_fallback_dir);
    if (status != modlab::nativeio::kStatusOk) {
        return status;
    }

    return modlab::nativeio::GetProcVirtualizer().Configure(std::move(snapshot));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeClearProcStealth(
    JNIEnv* /*env*/,
    jobject /*thiz*/) noexcept {
    modlab::nativeio::GetProcVirtualizer().Clear();
    return modlab::nativeio::kStatusOk;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeSetProcessShortName(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring name) noexcept {
    if (env == nullptr || name == nullptr) {
        return modlab::nativeio::kStatusInvalidArgument;
    }
    std::string short_name;
    const int status = CopyOptionalString(env, name, short_name);
    if (status != modlab::nativeio::kStatusOk) {
        return status;
    }
    return modlab::nativeio::GetProcVirtualizer().SetProcessShortName(short_name);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeInstallSeccompHook(
    JNIEnv* env, jobject /*thiz*/, jstring guest_cmdline, jboolean debug) noexcept {
    if (env == nullptr) return modlab::nativeio::kStatusInvalidArgument;
    std::string cmdline;
    const int status = CopyOptionalString(env, guest_cmdline, cmdline);
    if (status != modlab::nativeio::kStatusOk) return status;
    return modlab::nativeio::GetSeccompSyscallHook().Install(cmdline, debug == JNI_TRUE);
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeGetSeccompStats(
    JNIEnv* env, jobject /*thiz*/) noexcept {
    if (env == nullptr) return nullptr;
    const auto stats = modlab::nativeio::GetSeccompSyscallHook().GetStats();
    jlongArray out = env->NewLongArray(5);
    if (out == nullptr) return nullptr;
    const jlong values[5] = {
        stats.installed ? 1L : 0L, static_cast<jlong>(stats.trap_count),
        static_cast<jlong>(stats.redirect_count), static_cast<jlong>(stats.proc_virtualized_count),
        static_cast<jlong>(stats.allowlist_range_count),
    };
    env->SetLongArrayRegion(out, 0, 5, values);
    return out;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeDumpSeccompEvents(
    JNIEnv* env, jobject /*thiz*/) noexcept {
    if (env == nullptr) return nullptr;
    return env->NewStringUTF(modlab::nativeio::GetSeccompSyscallHook().DumpRecentEvents().c_str());
}

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeSetProcessDumpable(
    JNIEnv* /*env*/, jobject /*thiz*/, jboolean dumpable) noexcept {
    return modlab::nativeio::GetProcVirtualizer().SetProcessDumpable(dumpable == JNI_TRUE);
}
