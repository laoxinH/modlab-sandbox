#include "dl_stealth_hooks.h"

#include "path_redirector.h"

#include <atomic>
#include <cstring>
#include <dlfcn.h>
#include <link.h>
#include <mutex>
#include <string>
#include <string_view>
#include <unordered_set>

namespace modlab::nativeio {

namespace {

constexpr std::size_t kMaxInternedPaths = 256;

using DlIteratePhdrCallback = int (*)(struct dl_phdr_info* info, std::size_t size, void* data);
using DlIteratePhdrFn = int (*)(DlIteratePhdrCallback callback, void* data);
using DladdrFn = int (*)(const void* addr, Dl_info* info);

std::atomic<void*> g_orig_dl_iterate_phdr{nullptr};
std::atomic<void*> g_orig_dladdr{nullptr};

std::mutex g_intern_mutex;
std::unordered_set<std::string> g_interned_paths;

bool MatchesSoname(std::string_view path, std::string_view soname) noexcept {
    if (path.size() < soname.size() || path.compare(path.size() - soname.size(), soname.size(), soname) != 0) {
        return false;
    }
    return path.size() == soname.size() || path[path.size() - soname.size() - 1] == '/';
}

bool StartsWithPrefix(std::string_view path, std::string_view prefix) noexcept {
    return path.size() >= prefix.size() && path.compare(0, prefix.size(), prefix) == 0;
}

bool ContainsAnyToken(std::string_view value, const std::vector<std::string>& tokens) noexcept {
    for (const auto& token : tokens) {
        if (!token.empty() && value.find(token) != std::string_view::npos) {
            return true;
        }
    }
    return false;
}

bool TryRewritePrefix(
    std::string_view raw_path,
    const std::vector<std::pair<std::string, std::string>>& rewrites,
    std::string& out_rewritten) {
    for (const auto& [from, to] : rewrites) {
        if (!from.empty() && PathRedirector::HasPathPrefix(raw_path, from)) {
            out_rewritten.assign(to);
            out_rewritten.append(raw_path.substr(from.size()));
            return true;
        }
    }
    return false;
}

struct WrappedPhdrContext {
    DlIteratePhdrCallback user_callback = nullptr;
    void* user_data = nullptr;
    std::shared_ptr<const ProcStealthSnapshot> snap;
};

int FilteredPhdrCallback(struct dl_phdr_info* info, std::size_t size, void* data) {
    auto* ctx = static_cast<WrappedPhdrContext*>(data);
    if (ctx == nullptr || ctx->user_callback == nullptr) {
        return 0;
    }
    if (info == nullptr || info->dlpi_name == nullptr || info->dlpi_name[0] == '\0' || !ctx->snap) {
        return ctx->user_callback(info, size, ctx->user_data);
    }
    try {
        std::string rewritten;
        const DlPathAction action = EvaluateDlPath(info->dlpi_name, *ctx->snap, rewritten);
        if (action == DlPathAction::kHide) {
            return 0;
        }
        if (action == DlPathAction::kRewrite) {
            struct dl_phdr_info copy = *info;
            copy.dlpi_name = rewritten.c_str();
            return ctx->user_callback(&copy, size, ctx->user_data);
        }
    } catch (...) {
        // Fall through to unmodified callback on allocation failure.
    }
    return ctx->user_callback(info, size, ctx->user_data);
}

void ResolveOriginalsOnce() noexcept {
    if (g_orig_dl_iterate_phdr.load(std::memory_order_acquire) == nullptr) {
        void* sym = dlsym(RTLD_DEFAULT, "dl_iterate_phdr");
        if (sym == nullptr) sym = dlsym(RTLD_NEXT, "dl_iterate_phdr");
        if (sym != nullptr) {
            void* expected = nullptr;
            g_orig_dl_iterate_phdr.compare_exchange_strong(expected, sym, std::memory_order_acq_rel);
        }
    }
    if (g_orig_dladdr.load(std::memory_order_acquire) == nullptr) {
        void* sym = dlsym(RTLD_DEFAULT, "dladdr");
        if (sym == nullptr) sym = dlsym(RTLD_NEXT, "dladdr");
        if (sym != nullptr) {
            void* expected = nullptr;
            g_orig_dladdr.compare_exchange_strong(expected, sym, std::memory_order_acq_rel);
        }
    }
}

int HookDlIteratePhdr(DlIteratePhdrCallback callback, void* data) {
    auto* orig = reinterpret_cast<DlIteratePhdrFn>(g_orig_dl_iterate_phdr.load(std::memory_order_acquire));
    if (orig == nullptr) {
        ResolveOriginalsOnce();
        orig = reinterpret_cast<DlIteratePhdrFn>(g_orig_dl_iterate_phdr.load(std::memory_order_acquire));
    }
    if (orig == nullptr) return 0;
    if (callback == nullptr || !GetProcVirtualizer().IsEnabled()) {
        return orig(callback, data);
    }
    auto snap = GetProcVirtualizer().LoadSnapshot();
    if (!snap) {
        return orig(callback, data);
    }
    WrappedPhdrContext ctx{callback, data, std::move(snap)};
    return orig(&FilteredPhdrCallback, &ctx);
}

int HookDladdr(const void* addr, Dl_info* info) {
    auto* orig = reinterpret_cast<DladdrFn>(g_orig_dladdr.load(std::memory_order_acquire));
    if (orig == nullptr) {
        ResolveOriginalsOnce();
        orig = reinterpret_cast<DladdrFn>(g_orig_dladdr.load(std::memory_order_acquire));
    }
    if (orig == nullptr) return 0;
    const int rc = orig(addr, info);
    if (rc == 0 || info == nullptr || info->dli_fname == nullptr || !GetProcVirtualizer().IsEnabled()) {
        return rc;
    }
    auto snap = GetProcVirtualizer().LoadSnapshot();
    if (!snap) {
        return rc;
    }
    try {
        std::string rewritten;
        const DlPathAction action = EvaluateDlPath(info->dli_fname, *snap, rewritten);
        if (action == DlPathAction::kHide) {
            std::memset(info, 0, sizeof(*info));
            return 0;
        }
        if (action == DlPathAction::kRewrite) {
            const char* stable = InternDlStealthPath(rewritten);
            if (stable != nullptr) {
                info->dli_fname = stable;
            }
        }
    } catch (...) {
        // Leave original Dl_info untouched under OOM.
    }
    return rc;
}

}  // namespace

bool ShouldHookDlStealthLibrary(const char* library_path) noexcept {
    if (library_path == nullptr || library_path[0] == '\0' || library_path[0] == '[') {
        return false;
    }
    const std::string_view view(library_path);
    if (view.find("linker64") != std::string_view::npos || view.find("[vdso]") != std::string_view::npos) {
        return false;
    }
    static constexpr std::string_view kExcludedLibs[] = {
        "libmodlab_io.so", "libmodlab_xposed.so", "libbytehook.so", "libshadowhook.so",
        "libshadowhook_nothing.so", "liblsplant.so", "libxdl.so", "libc.so", "libdl.so", "libm.so",
    };
    for (const auto& soname : kExcludedLibs) {
        if (MatchesSoname(view, soname)) {
            return false;
        }
    }
    static constexpr std::string_view kExcludedSystemPrefixes[] = {
        "/system/", "/system_ext/", "/apex/", "/vendor/", "/product/", "/odm/",
        "/system_dlkm/", "/vendor_dlkm/", "/odm_dlkm/",
    };
    for (const auto& prefix : kExcludedSystemPrefixes) {
        if (StartsWithPrefix(view, prefix)) {
            return false;
        }
    }
    return true;
}

DlPathAction EvaluateDlPath(
    std::string_view raw_path,
    const ProcStealthSnapshot& snap,
    std::string& out_rewritten) {
    out_rewritten.clear();
    if (raw_path.empty()) {
        return DlPathAction::kPassThrough;
    }
    if (TryRewritePrefix(raw_path, snap.reverse_readlink_rewrites, out_rewritten) ||
        TryRewritePrefix(raw_path, snap.path_rewrites, out_rewritten)) {
        if (ContainsAnyToken(out_rewritten, snap.hide_tokens)) {
            out_rewritten.clear();
            return DlPathAction::kHide;
        }
        return DlPathAction::kRewrite;
    }
    if (ContainsAnyToken(raw_path, snap.hide_tokens)) {
        return DlPathAction::kHide;
    }
    return DlPathAction::kPassThrough;
}

const char* InternDlStealthPath(std::string_view path) noexcept {
    if (path.empty()) return nullptr;
    try {
        std::lock_guard<std::mutex> lock(g_intern_mutex);
        std::string key(path);
        auto it = g_interned_paths.find(key);
        if (it != g_interned_paths.end()) {
            return it->c_str();
        }
        if (g_interned_paths.size() >= kMaxInternedPaths) {
            return nullptr;
        }
        auto [inserted_it, _] = g_interned_paths.emplace(std::move(key));
        return inserted_it->c_str();
    } catch (...) {
        return nullptr;
    }
}

void AppendDlStealthHookEntries(std::vector<GotHookEntry>& out) noexcept {
    if (!GetProcVirtualizer().IsEnabled()) {
        return;
    }
    ResolveOriginalsOnce();
    constexpr auto kFilter = &ShouldHookDlStealthLibrary;
    try {
        out.push_back(GotHookEntry{
            "dl_iterate_phdr",
            reinterpret_cast<void*>(&HookDlIteratePhdr),
            &g_orig_dl_iterate_phdr,
            kFilter,
        });
        out.push_back(GotHookEntry{
            "dladdr",
            reinterpret_cast<void*>(&HookDladdr),
            &g_orig_dladdr,
            kFilter,
        });
    } catch (...) {
        // Best-effort under OOM.
    }
}

void RestoreDlStealthHooks(ElfGotPatcher& patcher) noexcept {
    patcher.RestoreSlotsForReplacement(reinterpret_cast<void*>(&HookDlIteratePhdr));
    patcher.RestoreSlotsForReplacement(reinterpret_cast<void*>(&HookDladdr));
}

}  // namespace modlab::nativeio
