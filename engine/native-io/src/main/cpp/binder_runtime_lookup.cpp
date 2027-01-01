#include "binder_runtime_lookup.h"

#include <android/log.h>
#include <elf.h>
#include <link.h>
#include <sys/system_properties.h>

#include <atomic>
#include <cstddef>
#include <cstring>
#include <string>
#include <string_view>
#include <vector>

namespace modlab::nativeio {

namespace {

constexpr const char* kTag = "ModLabBinderHook";
constexpr const char* kRuntimeLibSuffix = "libandroid_runtime.so";
constexpr std::size_t kMaxSigLen = 128;

struct Segment {
    std::uintptr_t start = 0;
    std::uintptr_t end = 0;
    int flags = 0;
};

struct ModuleInfo {
    bool found = false;
    std::vector<Segment> segments;
};

using IsHandlingFn = jboolean (*)(JNIEnv*, jclass);

std::atomic<void*> g_original_is_handling{nullptr};
std::atomic<LoopbackUnparcelPredicate> g_unparcel_predicate{nullptr};
std::atomic<bool> g_is_handling_installed{false};

bool ClearJniException(JNIEnv* env) noexcept {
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
        out->segments.push_back(
            Segment{start, start + static_cast<std::uintptr_t>(ph.p_memsz), static_cast<int>(ph.p_flags)});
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

jboolean HookIsDirectlyHandlingTransaction(JNIEnv* env, jclass clazz) {
    const auto predicate = g_unparcel_predicate.load(std::memory_order_acquire);
    if (predicate != nullptr && predicate()) {
        return JNI_TRUE;
    }
    auto* original = reinterpret_cast<IsHandlingFn>(g_original_is_handling.load(std::memory_order_acquire));
    return original != nullptr ? original(env, clazz) : JNI_FALSE;
}

bool TryInstallOnBinderMethod(JNIEnv* env, jclass binder_class, const char* method_name) noexcept {
    jmethodID mid = env->GetStaticMethodID(binder_class, method_name, "()Z");
    if (ClearJniException(env) || mid == nullptr) return false;

    const std::uintptr_t orig_addr = FindAndroidRuntimeJniMethod(method_name, "()Z", "()Z");
    if (orig_addr == 0) return false;

    g_original_is_handling.store(reinterpret_cast<void*>(orig_addr), std::memory_order_release);
    JNINativeMethod method = {
        const_cast<char*>(method_name),
        const_cast<char*>("()Z"),
        reinterpret_cast<void*>(&HookIsDirectlyHandlingTransaction),
    };
    const jint reg = env->RegisterNatives(binder_class, &method, 1);
    if (reg != JNI_OK || ClearJniException(env)) {
        g_original_is_handling.store(nullptr, std::memory_order_release);
        return false;
    }
    __android_log_print(ANDROID_LOG_INFO, kTag, "Binder.%s loopback guard installed", method_name);
    return true;
}

}  // namespace

std::uintptr_t FindAndroidRuntimeJniMethod(
    const char* method_name,
    const char* sig_prefix,
    const char* sig_contains) noexcept {
    if (method_name == nullptr || method_name[0] == '\0') return 0;

    ModuleInfo mod;
    dl_iterate_phdr(CollectRuntimeSegments, &mod);
    if (!mod.found) return 0;

    const std::string_view needle(method_name);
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

    const std::string_view prefix(sig_prefix != nullptr ? sig_prefix : "");
    const std::string_view contains(sig_contains != nullptr ? sig_contains : "");
    for (const auto name_addr : name_addrs) {
        for (const auto& seg : mod.segments) {
            if ((seg.flags & PF_R) == 0) continue;
            std::uintptr_t cursor = (seg.start + sizeof(void*) - 1) & ~(sizeof(void*) - 1);
            while (seg.end >= 3 * sizeof(void*) && cursor <= seg.end - 3 * sizeof(void*)) {
                const auto* entry = reinterpret_cast<const std::uintptr_t*>(cursor);
                if (entry[0] == name_addr && HasSegmentFlag(mod, entry[1], PF_R) &&
                    HasSegmentFlag(mod, entry[2], PF_X)) {
                    std::string sig;
                    if (ReadModuleCString(mod, entry[1], sig) &&
                        (prefix.empty() || sig.rfind(prefix, 0) == 0) &&
                        (contains.empty() || sig.find(contains) != std::string::npos)) {
                        return entry[2];
                    }
                }
                cursor += sizeof(void*);
            }
        }
    }
    return 0;
}

bool InstallBinderHandlingTransactionHook(
    JNIEnv* env,
    LoopbackUnparcelPredicate is_loopback_unparcel) noexcept {
    if (env == nullptr || is_loopback_unparcel == nullptr) return false;
    char prop[PROP_VALUE_MAX] = {};
    if (__system_property_get("debug.modlab.binder_attr_guard", prop) > 0 &&
        (std::strcmp(prop, "off") == 0 || std::strcmp(prop, "0") == 0 || std::strcmp(prop, "false") == 0)) {
        __android_log_print(ANDROID_LOG_INFO, kTag, "Binder.isDirectlyHandlingTransactionNative guard skipped by prop");
        return false;
    }
    g_unparcel_predicate.store(is_loopback_unparcel, std::memory_order_release);
    if (g_is_handling_installed.load(std::memory_order_acquire)) return true;

    jclass binder_class = env->FindClass("android/os/Binder");
    if (ClearJniException(env) || binder_class == nullptr) return false;

    const bool ok = TryInstallOnBinderMethod(env, binder_class, "isDirectlyHandlingTransactionNative") ||
                    TryInstallOnBinderMethod(env, binder_class, "isDirectlyHandlingTransaction");
    env->DeleteLocalRef(binder_class);
    if (ok) {
        g_is_handling_installed.store(true, std::memory_order_release);
    } else {
        __android_log_print(
            ANDROID_LOG_WARN,
            kTag,
            "Binder.isDirectlyHandlingTransactionNative unavailable; AttributionSource loopback may fallback");
    }
    return ok;
}

}  // namespace modlab::nativeio
