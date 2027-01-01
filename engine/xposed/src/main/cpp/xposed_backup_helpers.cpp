#include "xposed_backup_helpers.h"

#include "scoped_local_ref.h"

namespace modlab::xposed {

namespace {

void ClearPendingException(JNIEnv* env) noexcept {
    if (env != nullptr && env->ExceptionCheck()) {
        env->ExceptionClear();
    }
}

}  // namespace

bool SyncBackupExecutableMetadata(JNIEnv* env, jobject backup_method,
                                  jobject target_method) noexcept {
    if (env == nullptr || backup_method == nullptr || target_method == nullptr) {
        return false;
    }
    try {
        JniLocalFrame frame(env, 16);
        ScopedLocalRef<jclass> executable_cls(env, env->FindClass("java/lang/reflect/Executable"));
        if (!executable_cls) {
            ClearPendingException(env);
            return false;
        }
        if (!env->IsInstanceOf(backup_method, executable_cls.Get()) ||
            !env->IsInstanceOf(target_method, executable_cls.Get())) {
            ClearPendingException(env);
            return false;
        }
        jfieldID flags_field = env->GetFieldID(executable_cls.Get(), "accessFlags", "I");
        jfieldID declaring_field =
            env->GetFieldID(executable_cls.Get(), "declaringClass", "Ljava/lang/Class;");
        if (flags_field == nullptr || declaring_field == nullptr) {
            ClearPendingException(env);
            return false;
        }

        const jint target_flags = env->GetIntField(target_method, flags_field);
        ScopedLocalRef<jobject> target_declaring(
            env, env->GetObjectField(target_method, declaring_field));
        if (env->ExceptionCheck() || !target_declaring) {
            ClearPendingException(env);
            return false;
        }

        env->SetIntField(backup_method, flags_field, target_flags);
        env->SetObjectField(backup_method, declaring_field, target_declaring.Get());
        if (env->ExceptionCheck()) {
            ClearPendingException(env);
            return false;
        }
        return true;
    } catch (...) {
        ClearPendingException(env);
        return false;
    }
}

}  // namespace modlab::xposed

extern "C" JNIEXPORT jboolean JNICALL
Java_com_modlab_sandbox_engine_xposed_XposedNativeBridge_nativeSyncBackupMetadata(
    JNIEnv* env, jobject /*thiz*/, jobject backup_method, jobject target_method) noexcept {
    return modlab::xposed::SyncBackupExecutableMetadata(env, backup_method, target_method)
               ? JNI_TRUE
               : JNI_FALSE;
}
