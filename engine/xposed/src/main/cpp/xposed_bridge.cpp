#include <android/log.h>
#include <jni.h>
#include <lsplant.hpp>

namespace {
constexpr const char* kLogTag = "ModLabXposed";
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_modlab_sandbox_engine_xposed_XposedNativeBridge_nativeIsLinked(
    JNIEnv* /*env*/,
    jobject /*thiz*/) noexcept {
    __android_log_print(ANDROID_LOG_DEBUG, kLogTag, "LSPlant bridge linked");
    return JNI_TRUE;
}
