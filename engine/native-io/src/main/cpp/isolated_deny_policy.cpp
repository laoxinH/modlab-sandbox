#include "isolated_deny_policy.h"

#include "native_io_status.h"
#include "path_redirector.h"
#include "plt_hook_backend.h"

#include <algorithm>
#include <atomic>
#include <jni.h>
#include <new>
#include <string_view>
#include <unistd.h>
#include <unordered_set>

namespace modlab::nativeio {

namespace {

std::atomic<bool> g_isolated_deny_active{false};
std::atomic<int> g_isolated_uid{-1};
std::atomic<bool> g_uid_hooks_registered{false};
std::shared_ptr<const std::vector<std::string>> g_isolated_deny_prefixes;

uid_t HookGetuid() {
    PltCallScope scope(__builtin_return_address(0));
    const int uid = g_isolated_uid.load(std::memory_order_acquire);
    if (uid > 0) return static_cast<uid_t>(uid);
    return CallOriginal(&HookGetuid);
}

uid_t HookGeteuid() {
    PltCallScope scope(__builtin_return_address(0));
    const int uid = g_isolated_uid.load(std::memory_order_acquire);
    if (uid > 0) return static_cast<uid_t>(uid);
    return CallOriginal(&HookGeteuid);
}

int HookGetresuid(uid_t* ruid, uid_t* euid, uid_t* suid) {
    PltCallScope scope(__builtin_return_address(0));
    const int uid = g_isolated_uid.load(std::memory_order_acquire);
    if (uid > 0) {
        const auto v = static_cast<uid_t>(uid);
        if (ruid != nullptr) *ruid = v;
        if (euid != nullptr) *euid = v;
        if (suid != nullptr) *suid = v;
        return 0;
    }
    return CallOriginal(&HookGetresuid, ruid, euid, suid);
}

void EnsureIsolatedUidPltHooks() noexcept {
    if (g_uid_hooks_registered.exchange(true, std::memory_order_acq_rel)) return;
    auto& backend = GetPltHookBackend();
    backend.RegisterSymbolHook("getuid", reinterpret_cast<void*>(&HookGetuid), nullptr);
    backend.RegisterSymbolHook("geteuid", reinterpret_cast<void*>(&HookGeteuid), nullptr);
    backend.RegisterSymbolHook("getresuid", reinterpret_cast<void*>(&HookGetresuid), nullptr);
    backend.RefreshLoadedLibraries();
}

}  // namespace

void ConfigureIsolatedUid(int uid) noexcept {
    g_isolated_uid.store(uid > 0 ? uid : -1, std::memory_order_release);
    if (uid > 0) EnsureIsolatedUidPltHooks();
}

int GetIsolatedUid() noexcept { return g_isolated_uid.load(std::memory_order_acquire); }

int ReplaceIsolatedDenyPrefixes(std::vector<std::string> prefixes) noexcept {
    try {
        std::unordered_set<std::string> seen;
        auto next = std::make_shared<std::vector<std::string>>();
        next->reserve(prefixes.size());
        for (const auto& raw : prefixes) {
            if (raw.empty() || raw.front() != '/') {
                continue;
            }
            ResolvedPath norm;
            if (!PathRedirector::NormalizePath(raw, norm) || norm.Empty()) {
                continue;
            }
            std::string normalized(norm.View());
            if (seen.insert(normalized).second) {
                next->push_back(std::move(normalized));
            }
        }
        std::sort(next->begin(), next->end(), [](const std::string& a, const std::string& b) {
            if (a.size() != b.size()) return a.size() > b.size();
            return a < b;
        });
        const bool active = !next->empty();
        std::atomic_store_explicit(
            &g_isolated_deny_prefixes,
            std::shared_ptr<const std::vector<std::string>>(std::move(next)),
            std::memory_order_release);
        g_isolated_deny_active.store(active, std::memory_order_release);
        return kStatusOk;
    } catch (const std::bad_alloc&) {
        return kStatusOutOfMemory;
    } catch (...) {
        return kStatusRuleSyncFailed;
    }
}

void ClearIsolatedDenyPrefixes() noexcept {
    g_isolated_deny_active.store(false, std::memory_order_release);
    g_isolated_uid.store(-1, std::memory_order_release);
    std::atomic_store_explicit(
        &g_isolated_deny_prefixes,
        std::shared_ptr<const std::vector<std::string>>(),
        std::memory_order_release);
}

bool IsIsolatedDeniedPath(const char* raw_path) noexcept {
    if (!g_isolated_deny_active.load(std::memory_order_acquire) || raw_path == nullptr || raw_path[0] != '/') {
        return false;
    }
    auto prefixes = std::atomic_load_explicit(&g_isolated_deny_prefixes, std::memory_order_acquire);
    if (!prefixes || prefixes->empty()) {
        return false;
    }
    ResolvedPath norm;
    if (!PathRedirector::NormalizePath(raw_path, norm) || norm.Empty()) {
        return false;
    }
    const std::string_view view = norm.View();
    for (const auto& prefix : *prefixes) {
        if (PathRedirector::HasPathPrefix(view, prefix)) {
            return true;
        }
    }
    return false;
}

std::shared_ptr<const std::vector<std::string>> LoadIsolatedDenyPrefixes() noexcept {
    return std::atomic_load_explicit(&g_isolated_deny_prefixes, std::memory_order_acquire);
}

}  // namespace modlab::nativeio

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeIoBridge_nativeConfigureIsolatedDeny(
    JNIEnv* env,
    jobject /*thiz*/,
    jobjectArray deny_prefixes,
    jint isolated_uid) noexcept {
    modlab::nativeio::ConfigureIsolatedUid(static_cast<int>(isolated_uid));
    if (env == nullptr || deny_prefixes == nullptr) {
        modlab::nativeio::ReplaceIsolatedDenyPrefixes({});
        return modlab::nativeio::kStatusOk;
    }
    try {
        const jsize len = env->GetArrayLength(deny_prefixes);
        if (env->ExceptionCheck() == JNI_TRUE || len <= 0) {
            if (env->ExceptionCheck() == JNI_TRUE) env->ExceptionClear();
            modlab::nativeio::ReplaceIsolatedDenyPrefixes({});
            return modlab::nativeio::kStatusOk;
        }
        std::vector<std::string> prefixes;
        prefixes.reserve(static_cast<std::size_t>(len));
        for (jsize i = 0; i < len; ++i) {
            auto* item = static_cast<jstring>(env->GetObjectArrayElement(deny_prefixes, i));
            if (env->ExceptionCheck() == JNI_TRUE) {
                env->ExceptionClear();
                return modlab::nativeio::kStatusInvalidArgument;
            }
            if (item == nullptr) continue;
            const char* chars = env->GetStringUTFChars(item, nullptr);
            if (chars != nullptr) {
                prefixes.emplace_back(chars);
                env->ReleaseStringUTFChars(item, chars);
            }
            env->DeleteLocalRef(item);
        }
        return modlab::nativeio::ReplaceIsolatedDenyPrefixes(std::move(prefixes));
    } catch (const std::bad_alloc&) {
        return modlab::nativeio::kStatusOutOfMemory;
    } catch (...) {
        return modlab::nativeio::kStatusRuleSyncFailed;
    }
}
