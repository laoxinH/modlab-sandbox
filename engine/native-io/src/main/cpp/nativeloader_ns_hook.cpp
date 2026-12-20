#include "nativeloader_ns_hook.h"

#include "path_redirector.h"

#include <android/dlext.h>
#include <atomic>
#include <cstdint>
#include <dlfcn.h>
#include <string>
#include <string_view>

namespace modlab::nativeio {

namespace {

using CreateNamespaceFn = android_namespace_t* (*)(
    const char* name,
    const char* ld_library_path,
    const char* default_library_path,
    uint64_t type,
    const char* permitted_when_isolated_path,
    android_namespace_t* parent);

std::atomic<void*> g_orig_create_namespace{nullptr};

bool MatchesNativeLoader(const char* library_path) noexcept {
    if (library_path == nullptr || library_path[0] == '\0') return false;
    constexpr std::string_view kTarget = "libnativeloader.so";
    const std::string_view view(library_path);
    if (view.size() < kTarget.size() ||
        view.compare(view.size() - kTarget.size(), kTarget.size(), kTarget) != 0) {
        return false;
    }
    return view.size() == kTarget.size() || view[view.size() - kTarget.size() - 1] == '/';
}

std::string RedirectSingleSegment(std::string_view segment, bool& changed) {
    if (segment.empty()) return {};
    const std::size_t bang = segment.find("!/");
    const std::string_view path_part = bang == std::string_view::npos ? segment : segment.substr(0, bang);
    const std::string_view suffix_part = bang == std::string_view::npos ? std::string_view{} : segment.substr(bang);

    std::string input(path_part);
    ResolvedPath resolved;
    const char* redirected = GetPathRedirector().Redirect(input.c_str(), resolved);
    if (redirected != nullptr && redirected != input.c_str() && std::string_view(redirected) != path_part) {
        changed = true;
        std::string out(redirected);
        out.append(suffix_part);
        return out;
    }
    return std::string(segment);
}

const char* RedirectColonPathList(const char* raw_list, std::string& storage) {
    if (raw_list == nullptr || raw_list[0] == '\0') return raw_list;
    const std::string_view list(raw_list);
    bool any_changed = false;
    std::string rebuilt;
    rebuilt.reserve(list.size() + 64);

    std::size_t start = 0;
    while (start <= list.size()) {
        const std::size_t colon = list.find(':', start);
        const std::size_t end = colon == std::string_view::npos ? list.size() : colon;
        if (start > 0) rebuilt.push_back(':');
        rebuilt.append(RedirectSingleSegment(list.substr(start, end - start), any_changed));
        if (colon == std::string_view::npos) break;
        start = colon + 1;
    }
    if (!any_changed) return raw_list;
    storage = std::move(rebuilt);
    return storage.c_str();
}

android_namespace_t* HookAndroidCreateNamespace(
    const char* name,
    const char* ld_library_path,
    const char* default_library_path,
    uint64_t type,
    const char* permitted_when_isolated_path,
    android_namespace_t* parent) {
    auto* orig = reinterpret_cast<CreateNamespaceFn>(g_orig_create_namespace.load(std::memory_order_acquire));
    if (orig == nullptr) {
        void* sym = dlsym(RTLD_DEFAULT, "android_create_namespace");
        if (sym == nullptr) sym = dlsym(RTLD_NEXT, "android_create_namespace");
        if (sym != nullptr) {
            void* expected = nullptr;
            g_orig_create_namespace.compare_exchange_strong(expected, sym, std::memory_order_acq_rel);
            orig = reinterpret_cast<CreateNamespaceFn>(sym);
        }
    }
    if (orig == nullptr) return nullptr;
    if (!GetPathRedirector().IsEnabled()) {
        return orig(name, ld_library_path, default_library_path, type, permitted_when_isolated_path, parent);
    }

    try {
        std::string ld_buf;
        std::string default_buf;
        std::string permitted_buf;
        const char* ld_out = RedirectColonPathList(ld_library_path, ld_buf);
        const char* default_out = RedirectColonPathList(default_library_path, default_buf);
        const char* permitted_out = RedirectColonPathList(permitted_when_isolated_path, permitted_buf);
        return orig(name, ld_out, default_out, type, permitted_out, parent);
    } catch (...) {
        return orig(name, ld_library_path, default_library_path, type, permitted_when_isolated_path, parent);
    }
}

}  // namespace

void AppendNativeLoaderNsHookEntries(std::vector<GotHookEntry>& out) noexcept {
    if (g_orig_create_namespace.load(std::memory_order_acquire) == nullptr) {
        void* sym = dlsym(RTLD_DEFAULT, "android_create_namespace");
        if (sym == nullptr) sym = dlsym(RTLD_NEXT, "android_create_namespace");
        if (sym != nullptr) {
            void* expected = nullptr;
            g_orig_create_namespace.compare_exchange_strong(expected, sym, std::memory_order_acq_rel);
        }
    }
    try {
        out.push_back(GotHookEntry{
            "android_create_namespace",
            reinterpret_cast<void*>(&HookAndroidCreateNamespace),
            &g_orig_create_namespace,
            &MatchesNativeLoader,
        });
    } catch (...) {
        // Best-effort under OOM.
    }
}

}  // namespace modlab::nativeio
