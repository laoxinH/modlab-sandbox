#include "native_crash_recorder.h"

#include <android/log.h>
#include <jni.h>
#include <signal.h>
#include <sys/syscall.h>
#include <unistd.h>

#include <atomic>
#include <cstddef>
#include <cstdint>

#include "native_crash_dump.h"
#include "seccomp_raw_syscall.h"

namespace modlab::nativeio {
namespace {

constexpr const char* kLogTag = "ModLabNativeCrash";
constexpr size_t kAltStackSize = 64 * 1024;

constexpr int kTrackedSignals[] = {
    SIGSEGV, SIGBUS, SIGABRT, SIGILL, SIGFPE, SIGTRAP,
};
constexpr size_t kTrackedSignalCount = sizeof(kTrackedSignals) / sizeof(kTrackedSignals[0]);

alignas(16) uint8_t g_alt_stack_mem[kAltStackSize] = {};
NativeCrashMetadataStorage g_meta = {};
struct sigaction g_prev_actions[kTrackedSignalCount] = {};
std::atomic<bool> g_installed{false};
std::atomic<bool> g_handling_crash{false};

void CopyBounded(char* dst, size_t dst_size, const char* src, const char* fallback) noexcept {
    if (dst_size == 0) return;
    const char* s = (src != nullptr && src[0] != '\0') ? src : fallback;
    size_t i = 0;
    for (; i + 1 < dst_size && s[i] != '\0'; ++i) {
        dst[i] = s[i];
    }
    dst[i] = '\0';
}

void CopySanitizedPkg(char* dst, size_t dst_size, const char* src) noexcept {
    if (dst_size == 0) return;
    const char* s = (src != nullptr && src[0] != '\0') ? src : "unknown";
    size_t i = 0;
    for (; i + 1 < dst_size && s[i] != '\0'; ++i) {
        const char c = s[i];
        const bool ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') ||
                        (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-';
        dst[i] = ok ? c : '_';
    }
    dst[i] = '\0';
}

int FindSignalSlot(int sig) noexcept {
    for (size_t i = 0; i < kTrackedSignalCount; ++i) {
        if (kTrackedSignals[i] == sig) return static_cast<int>(i);
    }
    return -1;
}

void RestoreDefaultAndReraise(int sig) noexcept {
    struct sigaction dfl {};
    dfl.sa_handler = SIG_DFL;
    sigemptyset(&dfl.sa_mask);
    sigaction(sig, &dfl, nullptr);
    sigset_t unblock {};
    sigemptyset(&unblock);
    sigaddset(&unblock, sig);
    sigprocmask(SIG_UNBLOCK, &unblock, nullptr);
    const long pid = modlab_raw_syscall6(__NR_getpid, 0, 0, 0, 0, 0, 0);
    const long tid = modlab_raw_syscall6(__NR_gettid, 0, 0, 0, 0, 0, 0);
    modlab_raw_syscall6(__NR_tgkill, pid, tid, sig, 0, 0, 0);
}

void CrashSignalHandler(int sig, siginfo_t* info, void* ucontext_raw) noexcept {
    if (g_handling_crash.exchange(true, std::memory_order_acq_rel)) {
        RestoreDefaultAndReraise(sig);
        return;
    }

    WriteNativeCrashDump(g_meta, sig, info, ucontext_raw);

    const int slot = FindSignalSlot(sig);
    if (slot >= 0) {
        const struct sigaction prev = g_prev_actions[slot];
        sigaction(sig, &prev, nullptr);
        if ((prev.sa_flags & SA_SIGINFO) != 0 && prev.sa_sigaction != nullptr &&
            prev.sa_sigaction != CrashSignalHandler) {
            prev.sa_sigaction(sig, info, ucontext_raw);
        } else if ((prev.sa_flags & SA_SIGINFO) == 0 && prev.sa_handler != SIG_DFL &&
                   prev.sa_handler != SIG_IGN && prev.sa_handler != nullptr) {
            prev.sa_handler(sig);
        }
    }
    RestoreDefaultAndReraise(sig);
}

}  // namespace

int InstallNativeCrashRecorder(const NativeCrashContextConfig& config) noexcept {
    if (config.logs_dir == nullptr || config.logs_dir[0] == '\0') {
        return -1;
    }
    CopyBounded(g_meta.logs_dir, sizeof(g_meta.logs_dir), config.logs_dir, "");
    CopyBounded(g_meta.package_name, sizeof(g_meta.package_name), config.package_name, "unknown");
    CopySanitizedPkg(g_meta.sanitized_pkg, sizeof(g_meta.sanitized_pkg), config.package_name);
    CopyBounded(g_meta.version_name, sizeof(g_meta.version_name), config.version_name, "unknown");
    CopyBounded(g_meta.process_name, sizeof(g_meta.process_name), config.process_name, g_meta.package_name);
    g_meta.version_code = config.version_code;
    g_meta.user_id = config.user_id;
    g_meta.slot_index = config.slot_index;

    if (g_installed.load(std::memory_order_acquire)) {
        return 0;
    }

    stack_t alt {};
    alt.ss_sp = g_alt_stack_mem;
    alt.ss_size = kAltStackSize;
    alt.ss_flags = 0;
    sigaltstack(&alt, nullptr);

    struct sigaction sa {};
    sa.sa_sigaction = CrashSignalHandler;
    sa.sa_flags = SA_SIGINFO | SA_ONSTACK;
    sigemptyset(&sa.sa_mask);

    for (size_t i = 0; i < kTrackedSignalCount; ++i) {
        if (sigaction(kTrackedSignals[i], &sa, &g_prev_actions[i]) != 0) {
            __android_log_print(
                ANDROID_LOG_WARN, kLogTag, "sigaction failed for signal %d", kTrackedSignals[i]);
        }
    }

    g_installed.store(true, std::memory_order_release);
    __android_log_print(
        ANDROID_LOG_INFO, kLogTag,
        "Installed native crash signal recorder for pkg=%s slot=:p%d dir=%s",
        g_meta.package_name, g_meta.slot_index, g_meta.logs_dir);
    return 0;
}

bool IsNativeCrashRecorderInstalled() noexcept {
    return g_installed.load(std::memory_order_acquire);
}

}  // namespace modlab::nativeio

namespace {

const char* GetUtfCharsOrNull(JNIEnv* env, jstring s) noexcept {
    return s != nullptr ? env->GetStringUTFChars(s, nullptr) : nullptr;
}

void ReleaseUtfCharsIfNeeded(JNIEnv* env, jstring s, const char* c) noexcept {
    if (s != nullptr && c != nullptr) env->ReleaseStringUTFChars(s, c);
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeCrashRecorderBridge_nativeInstallCrashHandler(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring logs_dir,
    jstring package_name,
    jstring version_name,
    jlong version_code,
    jint user_id,
    jint slot_index,
    jstring process_name) {
    const char* logs_c = GetUtfCharsOrNull(env, logs_dir);
    const char* pkg_c = GetUtfCharsOrNull(env, package_name);
    const char* ver_c = GetUtfCharsOrNull(env, version_name);
    const char* proc_c = GetUtfCharsOrNull(env, process_name);

    modlab::nativeio::NativeCrashContextConfig cfg {};
    cfg.logs_dir = logs_c;
    cfg.package_name = pkg_c;
    cfg.version_name = ver_c;
    cfg.version_code = static_cast<int64_t>(version_code);
    cfg.user_id = static_cast<int32_t>(user_id);
    cfg.slot_index = static_cast<int32_t>(slot_index);
    cfg.process_name = proc_c;

    const int rc = modlab::nativeio::InstallNativeCrashRecorder(cfg);

    ReleaseUtfCharsIfNeeded(env, process_name, proc_c);
    ReleaseUtfCharsIfNeeded(env, version_name, ver_c);
    ReleaseUtfCharsIfNeeded(env, package_name, pkg_c);
    ReleaseUtfCharsIfNeeded(env, logs_dir, logs_c);
    return static_cast<jint>(rc);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_modlab_sandbox_engine_nativeio_NativeCrashRecorderBridge_nativeIsCrashHandlerInstalled(
    JNIEnv* /*env*/,
    jobject /*thiz*/) {
    return modlab::nativeio::IsNativeCrashRecorderInstalled() ? JNI_TRUE : JNI_FALSE;
}
