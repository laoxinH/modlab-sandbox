#include "native_io_status.h"
#include "path_redirector.h"
#include "plt_hook_backend.h"
#include "posix_io_hooks.h"

#include <android/log.h>
#include <jni.h>
#include <new>
#include <string>
#include <utility>
#include <vector>

namespace {

constexpr const char* kLogTag = "ModLabNativeIo";

/** RAII guard ensuring every JNI local reference is released promptly. */
template <typename T>
class ScopedLocalRef final {
public:
    ScopedLocalRef(JNIEnv* env, T ref) noexcept : env_(env), ref_(ref) {}
    ~ScopedLocalRef() noexcept {
        if (env_ != nullptr && ref_ != nullptr) {
            env_->DeleteLocalRef(ref_);
        }
    }

    ScopedLocalRef(const ScopedLocalRef&) = delete;
    ScopedLocalRef& operator=(const ScopedLocalRef&) = delete;

    T get() const noexcept { return ref_; }
    explicit operator bool() const noexcept { return ref_ != nullptr; }

private:
    JNIEnv* env_;
    T ref_;
};

/** RAII guard for JNI modified-UTF-8 string buffers. */
class ScopedUtfChars final {
public:
    ScopedUtfChars(JNIEnv* env, jstring str) noexcept : env_(env), str_(str) {
        if (env_ != nullptr && str_ != nullptr) {
            chars_ = env_->GetStringUTFChars(str_, nullptr);
        }
    }

    ~ScopedUtfChars() noexcept {
        if (env_ != nullptr && str_ != nullptr && chars_ != nullptr) {
            env_->ReleaseStringUTFChars(str_, chars_);
        }
    }

    ScopedUtfChars(const ScopedUtfChars&) = delete;
    ScopedUtfChars& operator=(const ScopedUtfChars&) = delete;

    const char* c_str() const noexcept { return chars_; }
    explicit operator bool() const noexcept { return chars_ != nullptr; }

private:
    JNIEnv* env_;
    jstring str_;
    const char* chars_ = nullptr;
};

bool ClearPendingException(JNIEnv* env) noexcept {
    if (env != nullptr && env->ExceptionCheck() == JNI_TRUE) {
        env->ExceptionClear();
        return true;
    }
    return false;
}

int CopyStringArray(JNIEnv* env, jobjectArray array, std::vector<std::string>& out) noexcept {
    if (array == nullptr) {
        out.clear();
        return modlab::nativeio::kStatusOk;
    }
    try {
        const jsize length = env->GetArrayLength(array);
        if (ClearPendingException(env) || length < 0) {
            return modlab::nativeio::kStatusInvalidArgument;
        }
        out.clear();
        out.reserve(static_cast<std::size_t>(length));
        for (jsize i = 0; i < length; ++i) {
            ScopedLocalRef<jstring> item(env, static_cast<jstring>(env->GetObjectArrayElement(array, i)));
            if (ClearPendingException(env) || !item) {
                return modlab::nativeio::kStatusInvalidArgument;
            }
            ScopedUtfChars utf(env, item.get());
            if (ClearPendingException(env) || !utf) {
                return modlab::nativeio::kStatusOutOfMemory;
            }
            out.emplace_back(utf.c_str());
        }
        return modlab::nativeio::kStatusOk;
    } catch (const std::bad_alloc&) {
        return modlab::nativeio::kStatusOutOfMemory;
    } catch (...) {
        return modlab::nativeio::kStatusRuleSyncFailed;
    }
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeInit(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jboolean debug) noexcept {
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
