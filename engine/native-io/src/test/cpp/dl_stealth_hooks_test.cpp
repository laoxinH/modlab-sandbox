#include "dl_stealth_hooks.h"

#include <cstdio>
#include <cstring>
#include <string>

namespace {

int g_failures = 0;

void ExpectTrue(bool cond, const char* expr) {
    if (!cond) {
        std::fprintf(stderr, "FAIL: %s\n", expr);
        ++g_failures;
    }
}

void ExpectEq(const std::string& actual, const std::string& expected, const char* label) {
    if (actual != expected) {
        std::fprintf(stderr, "FAIL: %s expected='%s' actual='%s'\n", label, expected.c_str(), actual.c_str());
        ++g_failures;
    }
}

void TestLibraryScopeFilter() {
    using modlab::nativeio::ShouldHookDlStealthLibrary;
    ExpectTrue(!ShouldHookDlStealthLibrary(nullptr), "null rejected");
    ExpectTrue(!ShouldHookDlStealthLibrary(""), "empty rejected");
    ExpectTrue(!ShouldHookDlStealthLibrary("[vdso]"), "vdso rejected");
    ExpectTrue(!ShouldHookDlStealthLibrary("/system/bin/linker64"), "linker64 rejected");
    ExpectTrue(!ShouldHookDlStealthLibrary("/system/lib64/libc.so"), "system libc rejected");
    ExpectTrue(!ShouldHookDlStealthLibrary("/apex/com.android.art/lib64/libart.so"), "apex libart rejected");
    ExpectTrue(!ShouldHookDlStealthLibrary("/vendor/lib64/egl/libGLESv2.so"), "vendor lib rejected");
    ExpectTrue(!ShouldHookDlStealthLibrary("/data/app/~~abc/com.modlab.sandbox/lib/arm64/libmodlab_io.so"),
               "libmodlab_io rejected");
    ExpectTrue(!ShouldHookDlStealthLibrary("/data/app/~~abc/com.modlab.sandbox/lib/arm64/libmodlab_xposed.so"),
               "libmodlab_xposed rejected");
    ExpectTrue(!ShouldHookDlStealthLibrary("/data/app/~~abc/com.modlab.sandbox/lib/arm64/liblsplant.so"),
               "liblsplant rejected");
    ExpectTrue(
        ShouldHookDlStealthLibrary(
            "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/0/lib/arm64-v8a/com.example.app/libguest.so"),
        "guest native lib allowed");
    ExpectTrue(ShouldHookDlStealthLibrary("/data/app/~~virtual==/com.example.app-u0/lib/arm64/libguest.so"),
               "virtual guest lib allowed");
}

void TestEvaluateDlPath() {
    using modlab::nativeio::DlPathAction;
    using modlab::nativeio::EvaluateDlPath;
    using modlab::nativeio::ProcStealthSnapshot;

    ProcStealthSnapshot snap;
    snap.hide_tokens = {"libmodlab_io", "liblsplant", "com.modlab.sandbox", "/modlab_sandbox/modules/"};
    snap.reverse_readlink_rewrites = {
        {"/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/0/lib/arm64-v8a/com.example.app",
         "/data/app/~~virtual==/com.example.app-u0/lib/arm64"},
        {"/data/data/com.modlab.sandbox/files/modlab_sandbox/users/0/lib/arm64-v8a/com.example.app",
         "/data/app/~~virtual==/com.example.app-u0/lib/arm64"},
        {"/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/0/data/com.example.app",
         "/data/user/0/com.example.app"},
    };

    std::string out;
    ExpectTrue(
        EvaluateDlPath(
            "/data/data/com.modlab.sandbox/files/modlab_sandbox/users/0/lib/arm64-v8a/com.example.app/libfoo.so",
            snap,
            out) == DlPathAction::kRewrite,
        "guest lib under /data/data rewritten");
    ExpectEq(out, "/data/app/~~virtual==/com.example.app-u0/lib/arm64/libfoo.so", "rewritten guest lib path");

    ExpectTrue(
        EvaluateDlPath(
            "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/0/data/com.example.app/lib-main/libc++_shared.so",
            snap,
            out) == DlPathAction::kRewrite,
        "guest data lib rewritten");
    ExpectEq(out, "/data/user/0/com.example.app/lib-main/libc++_shared.so", "rewritten guest data lib");

    ExpectTrue(
        EvaluateDlPath("/data/app/~~xyz/com.modlab.sandbox/lib/arm64/libmodlab_io.so", snap, out) ==
            DlPathAction::kHide,
        "host sandbox lib hidden");
    ExpectTrue(
        EvaluateDlPath("/system/lib64/libz.so", snap, out) == DlPathAction::kPassThrough,
        "system library passed through");
}

void TestInternStability() {
    using modlab::nativeio::InternDlStealthPath;
    const char* p1 = InternDlStealthPath("/data/app/~~virtual==/com.example.app-u0/lib/arm64/libalpha.so");
    ExpectTrue(p1 != nullptr, "first intern non-null");
    for (int i = 0; i < 64; ++i) {
        const std::string extra =
            "/data/app/~~virtual==/com.example.app-u0/lib/arm64/libextra_" + std::to_string(i) + ".so";
        ExpectTrue(InternDlStealthPath(extra) != nullptr, "extra intern non-null");
    }
    const char* p2 = InternDlStealthPath("/data/app/~~virtual==/com.example.app-u0/lib/arm64/libalpha.so");
    ExpectTrue(p1 == p2, "interned pointer identity stable across rehashes");
    ExpectTrue(
        std::strcmp(p1, "/data/app/~~virtual==/com.example.app-u0/lib/arm64/libalpha.so") == 0,
        "interned content intact");
}

}  // namespace

int main() {
    TestLibraryScopeFilter();
    TestEvaluateDlPath();
    TestInternStability();
    if (g_failures == 0) {
        std::printf("dl_stealth_hooks_test: ALL PASSED\n");
        return 0;
    }
    std::fprintf(stderr, "dl_stealth_hooks_test: %d FAILURES\n", g_failures);
    return 1;
}
