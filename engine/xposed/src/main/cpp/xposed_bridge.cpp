#include <android/log.h>
#include <jni.h>
#include <lsplant.hpp>

#include <atomic>
#include <mutex>
#include <string_view>

#include "elf_symbol_resolver.h"
#include "scoped_local_ref.h"
#include "shadowhook_adapter.h"

namespace {

constexpr const char* kLogTag = "ModLabXposed";

namespace status {
constexpr jint kOk = 0;
constexpr jint kErrInvalidArgument = -1001;
constexpr jint kErrNotInitialized = -1002;
constexpr jint kErrLibartNotFound = -1003;
constexpr jint kErrLsplantInitFailed = -1004;
constexpr jint kErrHookFailed = -1005;
constexpr jint kErrUnhookFailed = -1006;
constexpr jint kErrDeoptimizeFailed = -1007;
[[maybe_unused]] constexpr jint kErrUnsupportedArch = -1008;
constexpr jint kErrJniException = -1009;
constexpr jint kErrInternal = -1010;
}  // namespace status

struct EngineRuntimeState {
    std::mutex init_mutex;
    std::atomic<bool> initialized{false};
    modlab::xposed::ElfSymbolResolver art_resolver;
    modlab::xposed::ShadowHookAdapter inline_hooker;
};

EngineRuntimeState& GetEngineState() noexcept {
    static EngineRuntimeState state;
    return state;
}

bool ClearPendingJniException(JNIEnv* env) noexcept {
    if (env == nullptr || !env->ExceptionCheck()) {
        return false;
    }
    env->ExceptionClear();
    return true;
}

void WriteStatus(JNIEnv* env, jintArray out_status, jint code) noexcept {
    if (env == nullptr || out_status == nullptr) {
        return;
    }
    if (env->GetArrayLength(out_status) > 0) {
        env->SetIntArrayRegion(out_status, 0, 1, &code);
        ClearPendingJniException(env);
    }
}

jint InitializeLsPlantLocked(JNIEnv* env, EngineRuntimeState& state) noexcept {
#if !defined(__aarch64__)
    (void)env;
    (void)state;
    return status::kErrUnsupportedArch;
#else
    if (!state.art_resolver.Initialize("/libart.so")) {
        return status::kErrLibartNotFound;
    }
    if (!state.inline_hooker.Initialize(false)) {
        return status::kErrLsplantInitFailed;
    }

    lsplant::InitInfo info{
        .inline_hooker =
            [&state](void* target, void* hooker) -> void* {
                return state.inline_hooker.Hook(target, hooker);
            },
        .inline_unhooker =
            [&state](void* func) -> bool { return state.inline_hooker.Unhook(func); },
        .art_symbol_resolver =
            [&state](std::string_view symbol) -> void* {
                return state.art_resolver.FindSymbol(symbol);
            },
        .art_symbol_prefix_resolver =
            [&state](std::string_view prefix) -> void* {
                return state.art_resolver.FindSymbolByPrefix(prefix);
            },
        .generated_class_name = "ModLabLspHooker_",
        .generated_source_name = "ModLabXposed",
        .generated_field_name = "hooker",
        .generated_method_name = "{target}",
    };

    const bool ok = lsplant::Init(env, info);
    if (ClearPendingJniException(env)) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "JNI exception during lsplant::Init");
        return status::kErrJniException;
    }
    if (!ok) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "lsplant::Init returned false");
        return status::kErrLsplantInitFailed;
    }
    state.initialized.store(true, std::memory_order_release);
    __android_log_print(ANDROID_LOG_INFO, kLogTag, "LSPlant initialized successfully");
    return status::kOk;
#endif
}

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_modlab_sandbox_engine_xposed_XposedNativeBridge_nativeIsLinked(
    JNIEnv* /*env*/, jobject /*thiz*/) noexcept {
    __android_log_print(ANDROID_LOG_DEBUG, kLogTag, "LSPlant bridge linked");
    return JNI_TRUE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_xposed_XposedNativeBridge_nativeInit(
    JNIEnv* env, jobject /*thiz*/) noexcept {
    if (env == nullptr) {
        return status::kErrInvalidArgument;
    }
    try {
        auto& state = GetEngineState();
        std::lock_guard<std::mutex> lock(state.init_mutex);
        if (state.initialized.load(std::memory_order_acquire)) {
            return status::kOk;
        }
        modlab::xposed::JniLocalFrame frame(env, 32);
        return InitializeLsPlantLocked(env, state);
    } catch (...) {
        ClearPendingJniException(env);
        return status::kErrInternal;
    }
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_modlab_sandbox_engine_xposed_XposedNativeBridge_nativeHook(
    JNIEnv* env, jobject /*thiz*/, jobject target_method, jobject hooker_object,
    jobject callback_method, jintArray out_status) noexcept {
    if (env == nullptr || target_method == nullptr || hooker_object == nullptr ||
        callback_method == nullptr) {
        WriteStatus(env, out_status, status::kErrInvalidArgument);
        return nullptr;
    }
    try {
        auto& state = GetEngineState();
        if (!state.initialized.load(std::memory_order_acquire)) {
            WriteStatus(env, out_status, status::kErrNotInitialized);
            return nullptr;
        }
        modlab::xposed::ScopedLocalRef<jobject> target_ref(env, env->NewLocalRef(target_method));
        modlab::xposed::ScopedLocalRef<jobject> hooker_ref(env, env->NewLocalRef(hooker_object));
        modlab::xposed::ScopedLocalRef<jobject> callback_ref(env,
                                                             env->NewLocalRef(callback_method));
        if (!target_ref || !hooker_ref || !callback_ref) {
            ClearPendingJniException(env);
            WriteStatus(env, out_status, status::kErrJniException);
            return nullptr;
        }

        modlab::xposed::ScopedLocalRef<jobject> backup(
            env, lsplant::Hook(env, target_ref.Get(), hooker_ref.Get(), callback_ref.Get()));
        if (ClearPendingJniException(env)) {
            WriteStatus(env, out_status, status::kErrJniException);
            return nullptr;
        }
        if (!backup) {
            WriteStatus(env, out_status, status::kErrHookFailed);
            return nullptr;
        }
        WriteStatus(env, out_status, status::kOk);
        return backup.Release();
    } catch (...) {
        ClearPendingJniException(env);
        WriteStatus(env, out_status, status::kErrInternal);
        return nullptr;
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_xposed_XposedNativeBridge_nativeUnhook(
    JNIEnv* env, jobject /*thiz*/, jobject target_method) noexcept {
    if (env == nullptr || target_method == nullptr) {
        return status::kErrInvalidArgument;
    }
    try {
        auto& state = GetEngineState();
        if (!state.initialized.load(std::memory_order_acquire)) {
            return status::kErrNotInitialized;
        }
        modlab::xposed::ScopedLocalRef<jobject> target_ref(env, env->NewLocalRef(target_method));
        if (!target_ref) {
            ClearPendingJniException(env);
            return status::kErrJniException;
        }
        const bool ok = lsplant::UnHook(env, target_ref.Get());
        if (ClearPendingJniException(env)) {
            return status::kErrJniException;
        }
        return ok ? status::kOk : status::kErrUnhookFailed;
    } catch (...) {
        ClearPendingJniException(env);
        return status::kErrInternal;
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_xposed_XposedNativeBridge_nativeDeoptimize(
    JNIEnv* env, jobject /*thiz*/, jobject target_method) noexcept {
    if (env == nullptr || target_method == nullptr) {
        return status::kErrInvalidArgument;
    }
    try {
        auto& state = GetEngineState();
        if (!state.initialized.load(std::memory_order_acquire)) {
            return status::kErrNotInitialized;
        }
        modlab::xposed::ScopedLocalRef<jobject> target_ref(env, env->NewLocalRef(target_method));
        if (!target_ref) {
            ClearPendingJniException(env);
            return status::kErrJniException;
        }
        const bool ok = lsplant::Deoptimize(env, target_ref.Get());
        if (ClearPendingJniException(env)) {
            return status::kErrJniException;
        }
        return ok ? status::kOk : status::kErrDeoptimizeFailed;
    } catch (...) {
        ClearPendingJniException(env);
        return status::kErrInternal;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_modlab_sandbox_engine_xposed_XposedNativeBridge_nativeIsHooked(
    JNIEnv* env, jobject /*thiz*/, jobject target_method) noexcept {
    if (env == nullptr || target_method == nullptr) {
        return JNI_FALSE;
    }
    try {
        auto& state = GetEngineState();
        if (!state.initialized.load(std::memory_order_acquire)) {
            return JNI_FALSE;
        }
        modlab::xposed::ScopedLocalRef<jobject> target_ref(env, env->NewLocalRef(target_method));
        if (!target_ref) {
            ClearPendingJniException(env);
            return JNI_FALSE;
        }
        const bool hooked = lsplant::IsHooked(env, target_ref.Get());
        ClearPendingJniException(env);
        return hooked ? JNI_TRUE : JNI_FALSE;
    } catch (...) {
        ClearPendingJniException(env);
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_xposed_XposedNativeBridge_nativeMakeClassInheritable(
    JNIEnv* env, jobject /*thiz*/, jclass target_class) noexcept {
    if (env == nullptr || target_class == nullptr) {
        return status::kErrInvalidArgument;
    }
    try {
        auto& state = GetEngineState();
        if (!state.initialized.load(std::memory_order_acquire)) {
            return status::kErrNotInitialized;
        }
        modlab::xposed::ScopedLocalRef<jclass> class_ref(
            env, static_cast<jclass>(env->NewLocalRef(target_class)));
        if (!class_ref) {
            ClearPendingJniException(env);
            return status::kErrJniException;
        }
        const bool ok = lsplant::MakeClassInheritable(env, class_ref.Get());
        if (ClearPendingJniException(env)) {
            return status::kErrJniException;
        }
        return ok ? status::kOk : status::kErrInternal;
    } catch (...) {
        ClearPendingJniException(env);
        return status::kErrInternal;
    }
}

// Runs the ORIGINAL native implementation of a hooked native method directly through the
// function pointer registered in its backup ArtMethod (LSPlant copies the target ArtMethod into
// the backup before patching the entry point; the native function pointer lives in its data
// field). Used for java.lang.reflect.Method#invoke: legacy Xposed modules routinely hook
// Method.invoke itself, so proceeding must not go back through reflection or through a virtual
// MethodHandle (both end up re-entering the generated hook stub and recurse until stack overflow).
// `method_object` is the receiver of the original Method.invoke call (the Method to invoke),
// `receiver` / `args` are the arguments of that reflective call.
extern "C" JNIEXPORT jobject JNICALL
Java_com_modlab_sandbox_engine_xposed_XposedNativeBridge_nativeInvokeOriginalNativeMethod(
    JNIEnv* env, jobject /*thiz*/, jobject backup_method, jobject method_object,
    jobject receiver, jobjectArray args, jintArray out_status) noexcept {
    if (env == nullptr || backup_method == nullptr || method_object == nullptr) {
        WriteStatus(env, out_status, status::kErrInvalidArgument);
        return nullptr;
    }
    try {
        auto& state = GetEngineState();
        if (!state.initialized.load(std::memory_order_acquire)) {
            WriteStatus(env, out_status, status::kErrNotInitialized);
            return nullptr;
        }
        modlab::xposed::ScopedLocalRef<jobject> backup_ref(env, env->NewLocalRef(backup_method));
        modlab::xposed::ScopedLocalRef<jobject> method_ref(env, env->NewLocalRef(method_object));
        if (!backup_ref || !method_ref) {
            ClearPendingJniException(env);
            WriteStatus(env, out_status, status::kErrJniException);
            return nullptr;
        }
        void* fn = lsplant::GetNativeFunction(env, backup_ref.Get());
        if (ClearPendingJniException(env)) {
            WriteStatus(env, out_status, status::kErrJniException);
            return nullptr;
        }
        if (fn == nullptr) {
            WriteStatus(env, out_status, status::kErrHookFailed);
            return nullptr;
        }
        using ReflectInvokeFn = jobject (*)(JNIEnv*, jobject, jobject, jobjectArray);
        WriteStatus(env, out_status, status::kOk);
        return reinterpret_cast<ReflectInvokeFn>(fn)(env, method_ref.Get(), receiver, args);
    } catch (...) {
        ClearPendingJniException(env);
        WriteStatus(env, out_status, status::kErrInternal);
        return nullptr;
    }
}


// Builds a java.lang.invoke.MethodHandleImpl bound DIRECTLY to the ArtMethod pointer stored in
// an LSPlant backup mirror (no name lookup, no vtable dispatch). `Lookup.unreflect(backup)`
// cannot be used for backup mirrors: LSPlant creates the backup Method mirror BEFORE copying
// the target ArtMethod into it, so the mirror's cached Java fields (`declaringClass` = generated
// hooker class, `accessFlags` = static) are stale and unreflect produces a STATIC handle of the
// wrong arity for instance methods; invoking a virtual handle would also re-resolve through the
// vtable back to the hooked entry. A DIRECT handle on the backup ArtMethod executes the original
// implementation body for both instance and (with STATIC kind) static targets.
// handle_kind follows java.lang.invoke.MethodHandle constants: INVOKE_DIRECT = 2, INVOKE_STATIC = 3.
extern "C" JNIEXPORT jobject JNICALL
Java_com_modlab_sandbox_engine_xposed_XposedNativeBridge_nativeCreateDirectHandle(
    JNIEnv* env, jobject /*thiz*/, jobject backup_method, jobject method_type, jint handle_kind,
    jintArray out_status) noexcept {
    if (env == nullptr || backup_method == nullptr || method_type == nullptr) {
        WriteStatus(env, out_status, status::kErrInvalidArgument);
        return nullptr;
    }
    try {
        jclass executable_cls = env->FindClass("java/lang/reflect/Executable");
        if (executable_cls == nullptr) {
            ClearPendingJniException(env);
            WriteStatus(env, out_status, status::kErrHookFailed);
            return nullptr;
        }
        jfieldID art_method_field = env->GetFieldID(executable_cls, "artMethod", "J");
        if (art_method_field == nullptr) {
            ClearPendingJniException(env);
            WriteStatus(env, out_status, status::kErrHookFailed);
            return nullptr;
        }
        jlong art_method = env->GetLongField(backup_method, art_method_field);
        if (ClearPendingJniException(env) || art_method == 0) {
            WriteStatus(env, out_status, status::kErrHookFailed);
            return nullptr;
        }
        jclass impl_cls = env->FindClass("java/lang/invoke/MethodHandleImpl");
        if (impl_cls == nullptr) {
            ClearPendingJniException(env);
            WriteStatus(env, out_status, status::kErrHookFailed);
            return nullptr;
        }
        jmethodID ctor = env->GetMethodID(impl_cls, "<init>", "(JILjava/lang/invoke/MethodType;)V");
        if (ctor == nullptr) {
            ClearPendingJniException(env);
            WriteStatus(env, out_status, status::kErrHookFailed);
            return nullptr;
        }
        jobject handle = env->NewObject(impl_cls, ctor, art_method, handle_kind, method_type);
        if (ClearPendingJniException(env) || handle == nullptr) {
            WriteStatus(env, out_status, status::kErrHookFailed);
            return nullptr;
        }
        WriteStatus(env, out_status, status::kOk);
        return handle;
    } catch (...) {
        ClearPendingJniException(env);
        WriteStatus(env, out_status, status::kErrInternal);
        return nullptr;
    }
}


// LSPlant builds the backup Method/Constructor mirror BEFORE copying the target ArtMethod into the
// backup slot, so the mirror's Java-cached fields keep values from the generated hooker class
// (`declaringClass` = ModLabLspHooker_*, `accessFlags` = static). Sync them back from the
// original target mirror so any Java-side consumer (Lookup.unreflect, getModifiers,
// getDeclaringClass, diagnostics) sees consistent metadata for the backup.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_modlab_sandbox_engine_xposed_XposedNativeBridge_nativeSyncBackupMetadata(
    JNIEnv* env, jobject /*thiz*/, jobject backup_method, jobject target_method) noexcept {
    if (env == nullptr || backup_method == nullptr || target_method == nullptr) {
        return JNI_FALSE;
    }
    try {
        jclass executable_cls = env->FindClass("java/lang/reflect/Executable");
        if (executable_cls == nullptr) {
            ClearPendingJniException(env);
            return JNI_FALSE;
        }
        jfieldID flags_field = env->GetFieldID(executable_cls, "accessFlags", "I");
        jfieldID declaring_field = env->GetFieldID(executable_cls, "declaringClass", "Ljava/lang/Class;");
        if (flags_field == nullptr || declaring_field == nullptr) {
            ClearPendingJniException(env);
            return JNI_FALSE;
        }
        jint flags = env->GetIntField(target_method, flags_field);
        modlab::xposed::ScopedLocalRef<jobject> declaring(env, env->GetObjectField(target_method, declaring_field));
        if (env->ExceptionCheck() || !declaring) {
            ClearPendingJniException(env);
            return JNI_FALSE;
        }
        env->SetIntField(backup_method, flags_field, flags);
        env->SetObjectField(backup_method, declaring_field, declaring.Get());
        if (env->ExceptionCheck()) {
            ClearPendingJniException(env);
            return JNI_FALSE;
        }
        return JNI_TRUE;
    } catch (...) {
        ClearPendingJniException(env);
        return JNI_FALSE;
    }
}
