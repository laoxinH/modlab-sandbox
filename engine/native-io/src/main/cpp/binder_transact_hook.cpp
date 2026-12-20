#include "binder_transact_hook.h"
#include "native_io_status.h"

#include <android/log.h>
#include <elf.h>
#include <link.h>

#include <atomic>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <string_view>
#include <vector>

namespace modlab::nativeio {

namespace {

constexpr const char* kTag = "ModLabBinderHook";
constexpr const char* kRuntimeLibSuffix = "libandroid_runtime.so";
constexpr const char* kMethodName = "transactNative";
constexpr const char* kMethodSignature = "(ILandroid/os/Parcel;Landroid/os/Parcel;I)Z";
constexpr const char* kDispatchMethodName = "dispatchTransact";
constexpr const char* kDispatchMethodSig =
    "(Landroid/os/IBinder;Ljava/lang/String;ILandroid/os/Parcel;Landroid/os/Parcel;I)Z";
constexpr std::size_t kMaxSigLen = 128;
constexpr jint kMaxTokenChars = 256;
constexpr int kMaxLoopbackDepth = 8;
constexpr jint kBinderHeaderMagicTsys = static_cast<jint>(0x53595354u);

struct Segment {
    std::uintptr_t start = 0;
    std::uintptr_t end = 0;
    int flags = 0;
};

struct ModuleInfo {
    bool found = false;
    std::vector<Segment> segments;
};

struct DescriptorFilter {
    bool intercept_all_except_denylist = false;
    std::vector<std::string> allowlist;
    std::vector<std::string> denylist;
};

using TransactFn = jboolean (*)(JNIEnv*, jobject, jint, jobject, jobject, jint);

std::atomic<void*> g_original_transact{nullptr};
std::atomic<bool> g_installed{false};
std::atomic<bool> g_enabled{false};
std::atomic<const DescriptorFilter*> g_filter{nullptr};

std::mutex g_config_mutex;
std::vector<DescriptorFilter*> g_retired_filters;

jclass g_dispatcher_class = nullptr;
jmethodID g_dispatch_method = nullptr;
jmethodID g_parcel_data_size = nullptr;
jmethodID g_parcel_data_position = nullptr;
jmethodID g_parcel_set_data_position = nullptr;
jmethodID g_parcel_read_int = nullptr;
jmethodID g_parcel_read_string = nullptr;

std::atomic<int64_t> g_total_calls{0};
std::atomic<int64_t> g_intercepted_calls{0};
std::atomic<int64_t> g_fallback_calls{0};
std::atomic<int64_t> g_passthrough_calls{0};

thread_local int g_passthrough_depth = 0;
thread_local int g_loopback_depth = 0;

struct ScopedLoopbackDepth final {
    ScopedLoopbackDepth() noexcept { ++g_loopback_depth; }
    ~ScopedLoopbackDepth() noexcept { --g_loopback_depth; }
    ScopedLoopbackDepth(const ScopedLoopbackDepth&) = delete;
    ScopedLoopbackDepth& operator=(const ScopedLoopbackDepth&) = delete;
};

bool ClearException(JNIEnv* env) noexcept {
    if (env != nullptr && env->ExceptionCheck() == JNI_TRUE) {
        env->ExceptionClear();
        return true;
    }
    return false;
}

int CollectRuntimeSegments(dl_phdr_info* info, std::size_t /*size*/, void* data) {
    auto* out = static_cast<ModuleInfo*>(data);
    if (info->dlpi_name == nullptr || std::strstr(info->dlpi_name, kRuntimeLibSuffix) == nullptr) {
        return 0;
    }
    out->found = true;
    out->segments.clear();
    const auto bias = static_cast<std::uintptr_t>(info->dlpi_addr);
    for (ElfW(Half) i = 0; i < info->dlpi_phnum; ++i) {
        const ElfW(Phdr)& ph = info->dlpi_phdr[i];
        if (ph.p_type != PT_LOAD) continue;
        const std::uintptr_t start = bias + static_cast<std::uintptr_t>(ph.p_vaddr);
        out->segments.push_back(Segment{start, start + static_cast<std::uintptr_t>(ph.p_memsz),
                                        static_cast<int>(ph.p_flags)});
    }
    return 1;
}

bool HasSegmentFlag(const ModuleInfo& mod, std::uintptr_t addr, int flag) noexcept {
    for (const auto& seg : mod.segments) {
        if ((seg.flags & flag) != 0 && addr >= seg.start && addr < seg.end) return true;
    }
    return false;
}

bool ReadModuleCString(const ModuleInfo& mod, std::uintptr_t addr, std::string& out) noexcept {
    out.clear();
    if (!HasSegmentFlag(mod, addr, PF_R)) return false;
    const auto* ptr = reinterpret_cast<const char*>(addr);
    for (std::size_t i = 0; i < kMaxSigLen; ++i) {
        if (!HasSegmentFlag(mod, addr + i, PF_R)) return false;
        if (ptr[i] == '\0') return !out.empty();
        out.push_back(ptr[i]);
    }
    return false;
}

std::uintptr_t FindOriginalTransactNative() noexcept {
    ModuleInfo mod;
    dl_iterate_phdr(CollectRuntimeSegments, &mod);
    if (!mod.found) return 0;

    const std::string_view needle(kMethodName);
    std::vector<std::uintptr_t> name_addrs;
    for (const auto& seg : mod.segments) {
        if ((seg.flags & PF_R) == 0) continue;
        const auto* base = reinterpret_cast<const char*>(seg.start);
        const std::size_t len = seg.end - seg.start;
        for (std::size_t i = 0; i + needle.size() < len; ++i) {
            if (std::memcmp(base + i, needle.data(), needle.size()) == 0 &&
                base[i + needle.size()] == '\0') {
                name_addrs.push_back(seg.start + i);
            }
        }
    }
    for (const auto name_addr : name_addrs) {
        for (const auto& seg : mod.segments) {
            if ((seg.flags & PF_R) == 0) continue;
            std::uintptr_t cursor = (seg.start + sizeof(void*) - 1) & ~(sizeof(void*) - 1);
            while (cursor + 2 * sizeof(void*) < seg.end) {
                const auto* entry = reinterpret_cast<const std::uintptr_t*>(cursor);
                if (entry[0] == name_addr && HasSegmentFlag(mod, entry[1], PF_R) &&
                    HasSegmentFlag(mod, entry[2], PF_X)) {
                    std::string sig;
                    if (ReadModuleCString(mod, entry[1], sig) &&
                        sig.find("Landroid/os/Parcel;") != std::string::npos && sig.rfind("(I", 0) == 0) {
                        return entry[2];
                    }
                }
                cursor += sizeof(void*);
            }
        }
    }
    return 0;
}

bool MatchesEntry(std::string_view token, const std::string& pattern) noexcept {
    if (pattern.empty()) return false;
    if (pattern.back() == '.') {
        return token.size() >= pattern.size() && token.substr(0, pattern.size()) == pattern;
    }
    return token == pattern;
}

bool MatchesFilter(const DescriptorFilter& filter, std::string_view token) noexcept {
    if (token.empty()) return false;
    if (filter.intercept_all_except_denylist) {
        for (const auto& denied : filter.denylist) {
            if (MatchesEntry(token, denied)) return false;
        }
        return true;
    }
    for (const auto& allowed : filter.allowlist) {
        if (MatchesEntry(token, allowed)) return true;
    }
    return false;
}

bool CopyJavaStrings(JNIEnv* env, jobjectArray arr, std::vector<std::string>& out) noexcept {
    out.clear();
    if (arr == nullptr) return true;
    const jsize count = env->GetArrayLength(arr);
    if (ClearException(env) || count < 0) return false;
    out.reserve(static_cast<std::size_t>(count));
    for (jsize i = 0; i < count; ++i) {
        auto* item = static_cast<jstring>(env->GetObjectArrayElement(arr, i));
        if (ClearException(env) || item == nullptr) continue;
        const char* chars = env->GetStringUTFChars(item, nullptr);
        if (!ClearException(env) && chars != nullptr) {
            out.emplace_back(chars);
            env->ReleaseStringUTFChars(item, chars);
        }
        env->DeleteLocalRef(item);
    }
    return true;
}

bool PeekInterfaceToken(JNIEnv* env, jobject data, std::string& out_token, jint& out_saved_pos) noexcept {
    out_token.clear();
    out_saved_pos = 0;
    if (data == nullptr || g_parcel_data_size == nullptr || g_parcel_data_position == nullptr ||
        g_parcel_set_data_position == nullptr || g_parcel_read_int == nullptr ||
        g_parcel_read_string == nullptr) {
        return false;
    }
    const jint total_size = env->CallIntMethod(data, g_parcel_data_size);
    if (ClearException(env) || total_size <= 0) return false;
    out_saved_pos = env->CallIntMethod(data, g_parcel_data_position);
    if (ClearException(env)) return false;

    jint token_offset = 0;
    if (total_size >= 16) {
        env->CallVoidMethod(data, g_parcel_set_data_position, 0);
        if (ClearException(env)) return false;
        (void)env->CallIntMethod(data, g_parcel_read_int);
        (void)env->CallIntMethod(data, g_parcel_read_int);
        const jint magic = env->CallIntMethod(data, g_parcel_read_int);
        if (!ClearException(env) && magic == kBinderHeaderMagicTsys) {
            token_offset = 12;
        }
    }

    env->CallVoidMethod(data, g_parcel_set_data_position, token_offset);
    if (ClearException(env)) {
        env->CallVoidMethod(data, g_parcel_set_data_position, out_saved_pos);
        ClearException(env);
        return false;
    }
    const jint declared = env->CallIntMethod(data, g_parcel_read_int);
    const bool plausible = !ClearException(env) && declared > 0 && declared <= kMaxTokenChars;
    if (plausible) {
        env->CallVoidMethod(data, g_parcel_set_data_position, token_offset);
        if (!ClearException(env)) {
            auto* jtok = static_cast<jstring>(env->CallObjectMethod(data, g_parcel_read_string));
            if (!ClearException(env) && jtok != nullptr) {
                const char* chars = env->GetStringUTFChars(jtok, nullptr);
                if (!ClearException(env) && chars != nullptr) {
                    out_token.assign(chars);
                    env->ReleaseStringUTFChars(jtok, chars);
                }
                env->DeleteLocalRef(jtok);
            }
        }
    }
    env->CallVoidMethod(data, g_parcel_set_data_position, out_saved_pos);
    ClearException(env);
    return !out_token.empty();
}

void RestoreParcels(JNIEnv* env, jobject data, jint saved_pos, jobject reply) noexcept {
    if (data != nullptr && g_parcel_set_data_position != nullptr) {
        env->CallVoidMethod(data, g_parcel_set_data_position, saved_pos);
        ClearException(env);
    }
    if (reply != nullptr && g_parcel_set_data_position != nullptr) {
        env->CallVoidMethod(reply, g_parcel_set_data_position, 0);
        ClearException(env);
    }
}

jboolean HookTransactNative(
    JNIEnv* env, jobject binder, jint code, jobject data, jobject reply, jint flags) {
    g_total_calls.fetch_add(1, std::memory_order_relaxed);
    auto* original = reinterpret_cast<TransactFn>(g_original_transact.load(std::memory_order_acquire));
    if (original == nullptr) return JNI_FALSE;

    if (g_passthrough_depth > 0) {
        g_passthrough_calls.fetch_add(1, std::memory_order_relaxed);
        return original(env, binder, code, data, reply, flags);
    }
    if (!g_enabled.load(std::memory_order_acquire) || g_loopback_depth >= kMaxLoopbackDepth ||
        g_dispatcher_class == nullptr || g_dispatch_method == nullptr) {
        return original(env, binder, code, data, reply, flags);
    }

    const DescriptorFilter* filter = g_filter.load(std::memory_order_acquire);
    if (filter == nullptr) {
        return original(env, binder, code, data, reply, flags);
    }

    std::string token;
    jint saved_pos = 0;
    if (!PeekInterfaceToken(env, data, token, saved_pos) || !MatchesFilter(*filter, token)) {
        return original(env, binder, code, data, reply, flags);
    }

    ScopedLoopbackDepth depth_guard;
    env->CallVoidMethod(data, g_parcel_set_data_position, 0);
    if (ClearException(env)) {
        RestoreParcels(env, data, saved_pos, reply);
        g_fallback_calls.fetch_add(1, std::memory_order_relaxed);
        return original(env, binder, code, data, reply, flags);
    }

    jstring jtoken = env->NewStringUTF(token.c_str());
    if (ClearException(env) || jtoken == nullptr) {
        RestoreParcels(env, data, saved_pos, reply);
        g_fallback_calls.fetch_add(1, std::memory_order_relaxed);
        return original(env, binder, code, data, reply, flags);
    }

    const jboolean handled = env->CallStaticBooleanMethod(
        g_dispatcher_class, g_dispatch_method, binder, jtoken, code, data, reply, flags);
    env->DeleteLocalRef(jtoken);

    if (!ClearException(env) && handled == JNI_TRUE) {
        g_intercepted_calls.fetch_add(1, std::memory_order_relaxed);
        return JNI_TRUE;
    }

    RestoreParcels(env, data, saved_pos, reply);
    g_fallback_calls.fetch_add(1, std::memory_order_relaxed);
    return original(env, binder, code, data, reply, flags);
}

bool CacheParcelMethodIds(JNIEnv* env) noexcept {
    jclass parcel = env->FindClass("android/os/Parcel");
    if (ClearException(env) || parcel == nullptr) return false;
    g_parcel_data_size = env->GetMethodID(parcel, "dataSize", "()I");
    g_parcel_data_position = env->GetMethodID(parcel, "dataPosition", "()I");
    g_parcel_set_data_position = env->GetMethodID(parcel, "setDataPosition", "(I)V");
    g_parcel_read_int = env->GetMethodID(parcel, "readInt", "()I");
    g_parcel_read_string = env->GetMethodID(parcel, "readString", "()Ljava/lang/String;");
    env->DeleteLocalRef(parcel);
    return !ClearException(env) && g_parcel_data_size != nullptr &&
           g_parcel_data_position != nullptr && g_parcel_set_data_position != nullptr &&
           g_parcel_read_int != nullptr && g_parcel_read_string != nullptr;
}

}  // namespace

int UpdateBinderLoopbackFilter(
    JNIEnv* env, jobjectArray allowlist, jobjectArray denylist, bool intercept_all_except_denylist) noexcept {
    auto* next = new (std::nothrow) DescriptorFilter();
    if (next == nullptr) return kStatusOutOfMemory;
    next->intercept_all_except_denylist = intercept_all_except_denylist;
    if (!CopyJavaStrings(env, allowlist, next->allowlist) ||
        !CopyJavaStrings(env, denylist, next->denylist)) {
        delete next;
        return kStatusInvalidArgument;
    }
    std::lock_guard<std::mutex> lock(g_config_mutex);
    const DescriptorFilter* prev = g_filter.exchange(next, std::memory_order_acq_rel);
    if (prev != nullptr) {
        g_retired_filters.push_back(const_cast<DescriptorFilter*>(prev));
    }
    return kStatusOk;
}

int InstallBinderTransactHook(
    JNIEnv* env,
    jclass dispatcher_class,
    jobjectArray allowlist,
    jobjectArray denylist,
    bool intercept_all_except_denylist) noexcept {
    if (env == nullptr || dispatcher_class == nullptr) return kStatusInvalidArgument;

    const int filter_status =
        UpdateBinderLoopbackFilter(env, allowlist, denylist, intercept_all_except_denylist);
    if (filter_status != kStatusOk) return filter_status;

    std::lock_guard<std::mutex> lock(g_config_mutex);
    jmethodID dispatch = env->GetStaticMethodID(dispatcher_class, kDispatchMethodName, kDispatchMethodSig);
    if (ClearException(env) || dispatch == nullptr) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "dispatchTransact method not found");
        return kStatusInvalidArgument;
    }
    if (g_dispatcher_class != nullptr) env->DeleteGlobalRef(g_dispatcher_class);
    g_dispatcher_class = static_cast<jclass>(env->NewGlobalRef(dispatcher_class));
    g_dispatch_method = dispatch;

    if (g_installed.load(std::memory_order_acquire)) {
        g_enabled.store(true, std::memory_order_release);
        return kStatusOk;
    }

    if (!CacheParcelMethodIds(env)) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Parcel JNI method lookup failed");
        return kStatusHookInstallFailed;
    }

    const std::uintptr_t orig_addr = FindOriginalTransactNative();
    if (orig_addr == 0) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "transactNative symbol table entry not found");
        return kStatusHookInstallFailed;
    }
    g_original_transact.store(reinterpret_cast<void*>(orig_addr), std::memory_order_release);

    jclass binder_proxy = env->FindClass("android/os/BinderProxy");
    if (ClearException(env) || binder_proxy == nullptr) return kStatusHookInstallFailed;
    static JNINativeMethod method = {
        const_cast<char*>(kMethodName),
        const_cast<char*>(kMethodSignature),
        reinterpret_cast<void*>(&HookTransactNative),
    };
    const jint reg = env->RegisterNatives(binder_proxy, &method, 1);
    env->DeleteLocalRef(binder_proxy);
    if (reg != JNI_OK || ClearException(env)) {
        g_original_transact.store(nullptr, std::memory_order_release);
        __android_log_print(ANDROID_LOG_ERROR, kTag, "RegisterNatives(BinderProxy.transactNative) failed");
        return kStatusHookInstallFailed;
    }

    g_installed.store(true, std::memory_order_release);
    g_enabled.store(true, std::memory_order_release);
    __android_log_print(ANDROID_LOG_INFO, kTag, "BinderProxy.transactNative loopback hook installed");
    return kStatusOk;
}

void SetBinderLoopbackEnabled(bool enabled) noexcept {
    g_enabled.store(enabled, std::memory_order_release);
}

bool IsBinderTransactHookInstalled() noexcept {
    return g_installed.load(std::memory_order_acquire);
}

void EnterBinderPassthrough() noexcept { ++g_passthrough_depth; }

void ExitBinderPassthrough() noexcept {
    if (g_passthrough_depth > 0) --g_passthrough_depth;
}

void GetBinderLoopbackStats(int64_t out[4]) noexcept {
    out[0] = g_total_calls.load(std::memory_order_relaxed);
    out[1] = g_intercepted_calls.load(std::memory_order_relaxed);
    out[2] = g_fallback_calls.load(std::memory_order_relaxed);
    out[3] = g_passthrough_calls.load(std::memory_order_relaxed);
}

}  // namespace modlab::nativeio

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_nativeio_BinderTransactHookBridge_nativeInstallHook(
    JNIEnv* env, jobject /*thiz*/, jclass dispatcher_class, jobjectArray allowlist,
    jobjectArray denylist, jboolean intercept_all_except_denylist) {
    return modlab::nativeio::InstallBinderTransactHook(
        env, dispatcher_class, allowlist, denylist, intercept_all_except_denylist == JNI_TRUE);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_nativeio_BinderTransactHookBridge_nativeUpdateFilter(
    JNIEnv* env, jobject /*thiz*/, jobjectArray allowlist, jobjectArray denylist,
    jboolean intercept_all_except_denylist) {
    return modlab::nativeio::UpdateBinderLoopbackFilter(
        env, allowlist, denylist, intercept_all_except_denylist == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_modlab_sandbox_engine_nativeio_BinderTransactHookBridge_nativeSetEnabled(
    JNIEnv* /*env*/, jobject /*thiz*/, jboolean enabled) {
    modlab::nativeio::SetBinderLoopbackEnabled(enabled == JNI_TRUE);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_modlab_sandbox_engine_nativeio_BinderTransactHookBridge_nativeIsInstalled(
    JNIEnv* /*env*/, jobject /*thiz*/) {
    return modlab::nativeio::IsBinderTransactHookInstalled() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_modlab_sandbox_engine_nativeio_BinderTransactHookBridge_nativeEnterPassthrough(
    JNIEnv* /*env*/, jobject /*thiz*/) {
    modlab::nativeio::EnterBinderPassthrough();
}

extern "C" JNIEXPORT void JNICALL
Java_com_modlab_sandbox_engine_nativeio_BinderTransactHookBridge_nativeExitPassthrough(
    JNIEnv* /*env*/, jobject /*thiz*/) {
    modlab::nativeio::ExitBinderPassthrough();
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_com_modlab_sandbox_engine_nativeio_BinderTransactHookBridge_nativeGetStats(
    JNIEnv* env, jobject /*thiz*/) {
    int64_t values[4] = {};
    modlab::nativeio::GetBinderLoopbackStats(values);
    jlongArray arr = env->NewLongArray(4);
    if (arr == nullptr) return nullptr;
    jlong jvals[4] = {values[0], values[1], values[2], values[3]};
    env->SetLongArrayRegion(arr, 0, 4, jvals);
    return arr;
}
