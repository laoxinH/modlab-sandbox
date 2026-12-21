#include "isolated_deny_policy.h"
#include "proc_content_filter.h"
#include "proc_vfd_table.h"
#include "proc_virtualizer.h"
#include "seccomp_snapshot.h"

#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <string>
#include <unistd.h>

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

void TestTidExtractionAndCanonicalFormat() {
    using namespace modlab::nativeio;
    ExpectTrue(ExtractProcOpenTid("/proc/self/maps", 28589) == 0, "self maps tid=0");
    ExpectTrue(ExtractProcOpenTid("/proc/28205/maps", 28589) == 0, "pid maps tid=0");
    ExpectTrue(ExtractProcOpenTid("/proc/28205/task/28589/maps", 99999) == 28589, "pid task tid extracted");
    ExpectTrue(ExtractProcOpenTid("/proc/self/task/31001/smaps", 99999) == 31001, "self task tid extracted");
    ExpectTrue(ExtractProcOpenTid("/proc/thread-self/maps", 28589) == 28589, "thread-self uses current_tid");
    ExpectTrue(ExtractProcOpenTid("/proc/thread-self/attr/current", 28589) == 28589, "thread-self attr tid");

    char buf[160];
    std::size_t len = 0;
    ExpectTrue(
        FormatProcVfdCanonicalPath(28205, static_cast<std::uint8_t>(SharedProcKind::kMaps), 28589, buf, sizeof(buf), len),
        "format task maps");
    ExpectEq(std::string(buf, len), "/proc/28205/task/28589/maps", "task maps canonical path");

    ExpectTrue(
        FormatProcVfdCanonicalPath(28205, static_cast<std::uint8_t>(SharedProcKind::kMaps), 0, buf, sizeof(buf), len),
        "format pid maps");
    ExpectEq(std::string(buf, len), "/proc/28205/maps", "pid maps canonical path");

    ExpectTrue(
        FormatProcVfdCanonicalPath(
            28205, static_cast<std::uint8_t>(SharedProcKind::kAttrCurrent), 28589, buf, sizeof(buf), len),
        "format task attr/current");
    ExpectEq(std::string(buf, len), "/proc/28205/task/28589/attr/current", "task attr/current canonical path");
}

void TestCrossLayerSharedVfdTable() {
    using namespace modlab::nativeio;
    ClearSharedProcVfds();

    ProcStealthSnapshot cfg;
    cfg.hide_tokens = {"com.modlab.sandbox"};
    cfg.process_short_name = "demo";
    ExpectTrue(GetProcVirtualizer().Configure(cfg) == 0, "configure ProcVirtualizer");

    const int pid = static_cast<int>(getpid());
    const int real_fd = open("/proc/self/maps", O_RDONLY);
    ExpectTrue(real_fd >= 0, "open real /proc/self/maps");

    const std::string task_path = "/proc/" + std::to_string(pid) + "/task/28589/maps";
    const int vfd = GetProcVirtualizer().VirtualizeOpenedFd(real_fd, ProcFileKind::kMaps, task_path.c_str());
    ExpectTrue(vfd >= 0 && vfd != real_fd, "PLT VirtualizeOpenedFd returned virtual fd");

    // Cross-layer: PLT opened vfd, seccomp RewriteReadlinkAsyncSafe resolves /proc/self/fd/<vfd>
    SeccompFlatSnapshot sc_snap{};
    sc_snap.proc_stealth_enabled = true;
    sc_snap.self_pid = pid;
    char rl_buf[160] = "/memfd:dalvik-jit-code-cache (deleted)";
    const std::string fd_query = "/proc/self/fd/" + std::to_string(vfd);
    const long rw_len = RewriteReadlinkAsyncSafe(
        sc_snap, AT_FDCWD, fd_query.c_str(), rl_buf, sizeof(rl_buf), static_cast<long>(std::strlen(rl_buf)));
    ExpectTrue(rw_len > 0, "seccomp RewriteReadlinkAsyncSafe hit shared table");
    ExpectEq(std::string(rl_buf, static_cast<std::size_t>(rw_len)), task_path, "PLT->seccomp task tid preserved");

    // Reverse cross-layer: seccomp tracks /proc/thread-self/maps, PLT RewriteReadlinkResult resolves it
    const int real_fd2 = open("/proc/self/maps", O_RDONLY);
    ExpectTrue(real_fd2 >= 0, "open real /proc/self/maps #2");
    const int vfd2 = VirtualizeProcFdAsyncSafe(sc_snap, real_fd2, SeccompProcKind::kMaps, "/proc/thread-self/maps");
    ExpectTrue(vfd2 >= 0 && vfd2 != real_fd2, "seccomp VirtualizeProcFdAsyncSafe returned virtual fd");

    char rl_buf2[160] = "/memfd:dalvik-jit-code-cache (deleted)";
    const std::string fd_query2 = "/proc/self/fd/" + std::to_string(vfd2);
    const ssize_t plt_len = GetProcVirtualizer().RewriteReadlinkResult(
        fd_query2.c_str(), rl_buf2, sizeof(rl_buf2), static_cast<ssize_t>(std::strlen(rl_buf2)));
    const int self_tid = static_cast<int>(gettid());
    const std::string expected_thread_path =
        "/proc/" + std::to_string(pid) + "/task/" + std::to_string(self_tid) + "/maps";
    ExpectEq(std::string(rl_buf2, static_cast<std::size_t>(plt_len)), expected_thread_path, "seccomp->PLT thread-self");

    GetProcVirtualizer().OnFdClosed(vfd);
    OnSeccompVirtualFdClosed(vfd2);
    ProcVfdEntry probe;
    ExpectTrue(!LookupSharedProcVfd(vfd, probe), "vfd removed after OnFdClosed");
    ExpectTrue(!LookupSharedProcVfd(vfd2, probe), "vfd2 removed after OnSeccompVirtualFdClosed");
    close(vfd);
    close(vfd2);
    GetProcVirtualizer().Clear();
}

void TestTruncatedAnonReservationNormalization() {
    using namespace modlab::nativeio;
    const std::string elf_res =
        "6d2684c000-6d2684f000 ---p 00000000 00:00 0                              "
        "[anon:dalvik-ElfFile reservation ...view-zulHewvLOn-sgJr2urXKRA==/oat/arm64/base.odex]";
    const std::string zero_seg =
        "6d26853000-6d26854000 rw-p 00000000 00:00 0                              "
        "[anon:dalvik-Zero-initialized seg...view-zulHewvLOn-sgJr2urXKRA==/oat/arm64/base.odex]";
    const std::string real_odex =
        "6d26833000-6d2684c000 r--p 00000000 fe:43 320041                         "
        "/data/app/~~U0IB==/com.google.android.webview-zul==/oat/arm64/base.odex";
    const std::string normal_anon =
        "12c00000-13000000 rw-p 00000000 00:00 0                                  "
        "[anon:dalvik-main space (region space)]";

    char out[2048];
    const std::size_t n1 = NormalizeTruncatedAnonMapsLine(elf_res.data(), elf_res.size(), out, sizeof(out));
    ExpectTrue(n1 > 0, "ElfFile reservation normalized");
    ExpectEq(
        std::string(out, n1),
        "6d2684c000-6d2684f000 ---p 00000000 00:00 0                              [anon:dalvik-ElfFile reservation]",
        "ElfFile reservation exact output");

    const std::size_t n2 = NormalizeTruncatedAnonMapsLine(zero_seg.data(), zero_seg.size(), out, sizeof(out));
    ExpectTrue(n2 > 0, "Zero-initialized seg normalized");
    ExpectEq(
        std::string(out, n2),
        "6d26853000-6d26854000 rw-p 00000000 00:00 0                              [anon:dalvik-Zero-initialized]",
        "Zero-initialized exact output");

    ExpectTrue(
        NormalizeTruncatedAnonMapsLine(real_odex.data(), real_odex.size(), out, sizeof(out)) == 0,
        "real file-backed odex (inode!=0) untouched");
    ExpectTrue(
        NormalizeTruncatedAnonMapsLine(normal_anon.data(), normal_anon.size(), out, sizeof(out)) == 0,
        "normal dalvik-main space untouched");

    // End-to-end FilterProcContent verifies zero dropped lines
    ProcStealthSnapshot snap;
    const std::string maps_in = elf_res + "\n" + real_odex + "\n" + normal_anon + "\n";
    const std::string maps_out = FilterProcContent(maps_in, ProcFileKind::kMaps, snap);
    ExpectTrue(maps_out.find("[anon:dalvik-ElfFile reservation]\n") != std::string::npos, "maps keeps normalized line");
    ExpectTrue(maps_out.find("/oat/arm64/base.odex]") == std::string::npos, "truncated suffix gone");
    ExpectTrue(maps_out.find(real_odex + "\n") != std::string::npos, "real odex preserved intact");
}

void TestIsolatedAttrContextVirtualization() {
    using namespace modlab::nativeio;
    ClearIsolatedDenyPrefixes();
    ProcStealthSnapshot cfg;
    ExpectTrue(GetProcVirtualizer().Configure(cfg) == 0, "configure ProcVirtualizer for attr test");

    // Normal (non-isolated) process: attr/current MUST NOT match and MUST pass through unchanged
    ProcFileKind kind = ProcFileKind::kNone;
    ExpectTrue(!GetProcVirtualizer().MatchProcFile("/proc/self/attr/current", kind), "normal process ignores attr/current");
    SeccompFlatSnapshot sc_normal{};
    sc_normal.proc_stealth_enabled = true;
    sc_normal.self_pid = static_cast<int>(getpid());
    sc_normal.isolated_uid = -1;
    SeccompProcKind sc_kind = SeccompProcKind::kNone;
    ExpectTrue(!MatchProcPathAsyncSafe(sc_normal, AT_FDCWD, "/proc/self/attr/current", sc_kind), "seccomp normal ignores attr");

    const std::string raw_ctx("u:r:untrusted_app_34:s0:c170,c257,c512,c768\0", 44);
    ExpectEq(FilterProcContent(raw_ctx, ProcFileKind::kAttrCurrent, cfg), raw_ctx, "normal filter passes attr unchanged");

    // Isolated process: attr/current and attr/prev match and rewrite preserving exact tail & NUL
    ConfigureIsolatedUid(99001);
    ExpectTrue(GetProcVirtualizer().MatchProcFile("/proc/self/attr/current", kind), "iso matches self attr/current");
    ExpectTrue(kind == ProcFileKind::kAttrCurrent, "iso kind is kAttrCurrent");
    ExpectTrue(GetProcVirtualizer().MatchProcFile("/proc/thread-self/attr/prev", kind), "iso matches thread-self attr/prev");
    ExpectTrue(kind == ProcFileKind::kAttrPrev, "iso kind is kAttrPrev");

    SeccompFlatSnapshot sc_iso = sc_normal;
    sc_iso.isolated_uid = 99001;
    ExpectTrue(MatchProcPathAsyncSafe(sc_iso, AT_FDCWD, "/proc/self/attr/current", sc_kind), "seccomp iso matches attr/current");
    ExpectTrue(sc_kind == SeccompProcKind::kAttrCurrent, "seccomp iso kind is kAttrCurrent");

    const std::string expected_ctx("u:r:isolated_app:s0:c170,c257,c512,c768\0", 40);
    ExpectEq(FilterProcContent(raw_ctx, ProcFileKind::kAttrCurrent, cfg), expected_ctx, "iso rewrites untrusted_app_34");

    // Also test plain untrusted_app:s0 with trailing newline
    char out[128];
    const std::string plain_ctx = "u:r:untrusted_app:s0:c1,c2\n";
    const std::size_t n = RewriteIsolatedAttrContext(plain_ctx.data(), plain_ctx.size(), out, sizeof(out));
    ExpectEq(std::string(out, n), "u:r:isolated_app:s0:c1,c2\n", "iso rewrites plain untrusted_app with newline");

    // Already isolated or init context stays unchanged
    const std::string init_ctx("u:r:init:s0\0", 12);
    ExpectTrue(RewriteIsolatedAttrContext(init_ctx.data(), init_ctx.size(), out, sizeof(out)) == 0, "init ctx untouched");

    ClearIsolatedDenyPrefixes();
    GetProcVirtualizer().Clear();
}

void TestHostArtAndCodeCacheAnonymization() {
    using namespace modlab::nativeio;
    ProcStealthSnapshot snap;
    snap.hide_tokens = {"com.modlab.sandbox"};
    const std::string host_art =
        "4c363000-4c3eb000 rw-p 00000000 00:00 0                                  "
        "[anon:dalvik-/data/user/0/com.modlab.sandbox/cache/oat_primary/arm64/base.art]";
    const std::string host_dex =
        "6ceaa48000-6ceab14000 r--p 00000000 fe:43 377766                         "
        "/data/data/com.modlab.sandbox/code_cache/b_37_f8dde71a419a2424.dex";
    const std::string host_odex =
        "6d0355a000-6d0356a000 r--p 00000000 fe:43 504160                         "
        "/data/app/~~abc==/com.modlab.sandbox-xyz==/oat/arm64/base.odex";

    const std::string maps_out = FilterProcContent(host_art + "\n" + host_dex + "\n" + host_odex + "\n",
                                                   ProcFileKind::kMaps, snap);
    ExpectEq(
        maps_out,
        "4c363000-4c3eb000 rw-p 00000000 00:00 0\n"
        "6ceaa48000-6ceab14000 r--p 00000000 00:00 0\n"
        "6d0355a000-6d0356a000 r--p 00000000 00:00 0\n",
        "host ART/code_cache/odex anonymized without VMA holes");

    const std::string smaps_in = host_dex + "\nSize:                816 kB\nRss:                 128 kB\n";
    const std::string smaps_out = FilterProcContent(smaps_in, ProcFileKind::kSmaps, snap);
    ExpectEq(
        smaps_out,
        "6ceaa48000-6ceab14000 r--p 00000000 00:00 0\nSize:                816 kB\nRss:                 128 kB\n",
        "smaps header anonymized and body preserved");
}

}  // namespace

int main() {
    TestTidExtractionAndCanonicalFormat();
    TestCrossLayerSharedVfdTable();
    TestTruncatedAnonReservationNormalization();
    TestIsolatedAttrContextVirtualization();
    TestHostArtAndCodeCacheAnonymization();
    if (g_failures == 0) {
        std::printf("proc_stealth_vfd_test: ALL PASSED\n");
        return 0;
    }
    std::fprintf(stderr, "proc_stealth_vfd_test: %d FAILURES\n", g_failures);
    return 1;
}
