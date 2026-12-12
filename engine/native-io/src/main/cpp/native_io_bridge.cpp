#include "plt_hook_backend.h"

#include <android/log.h>
#include <jni.h>
#include <string>

namespace {
constexpr const char* kLogTag = "ModLabNativeIo";
}

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeInit(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jboolean debug) noexcept {
    auto& backend = modlab::nativeio::GetPltHookBackend();
    const int status = backend.Initialize(debug == JNI_TRUE);
    __android_log_print(
        ANDROID_LOG_INFO,
        kLogTag,
        "NativeIo initialized with backend=%.*s status=%d",
        static_cast<int>(backend.BackendName().size()),
        backend.BackendName().data(),
        status);
    return status;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeBackendName(
    JNIEnv* env,
    jobject /*thiz*/) noexcept {
    const auto name = std::string(modlab::nativeio::GetPltHookBackend().BackendName());
    return env->NewStringUTF(name.c_str());
}
