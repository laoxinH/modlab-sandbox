#include "native_crash_dump.h"

#include <fcntl.h>
#include <sys/syscall.h>
#include <time.h>
#include <ucontext.h>
#include <unistd.h>

#include <cstddef>
#include <cstdint>

#include "seccomp_raw_syscall.h"

namespace modlab::nativeio {
namespace {

constexpr size_t kMaxFrames = 24;
constexpr size_t kPathBufLen = 128;

struct FrameSymbol {
    uint64_t vma_start = 0;
    uint64_t file_offset = 0;
    char path[kPathBufLen] = {};
    bool resolved = false;
};

struct MapsLine {
    uint64_t start = 0;
    uint64_t end = 0;
    uint64_t offset = 0;
    bool readable = false;
    const char* path = nullptr;
    size_t path_len = 0;
};

class SafeWriter {
public:
    explicit SafeWriter(int fd) noexcept : fd_(fd) {}

    void Flush() noexcept {
        if (fd_ < 0 || pos_ == 0) return;
        size_t written = 0;
        while (written < pos_) {
            const long rc = modlab_raw_syscall6(
                __NR_write, fd_, reinterpret_cast<long>(buf_ + written),
                static_cast<long>(pos_ - written), 0, 0, 0);
            if (rc <= 0) break;
            written += static_cast<size_t>(rc);
        }
        pos_ = 0;
    }

    void Char(char c) noexcept {
        if (pos_ >= sizeof(buf_)) Flush();
        buf_[pos_++] = c;
    }

    void Str(const char* s) noexcept {
        if (s == nullptr) return;
        while (*s != '\0') Char(*s++);
    }

    void Line(const char* s) noexcept {
        Str(s);
        Char('\n');
    }

    void Dec(int64_t value) noexcept {
        if (value < 0) {
            Char('-');
            Udec(static_cast<uint64_t>(-(value + 1)) + 1ULL);
        } else {
            Udec(static_cast<uint64_t>(value));
        }
    }

    void Udec(uint64_t value) noexcept {
        char tmp[24];
        size_t n = 0;
        do {
            tmp[n++] = static_cast<char>('0' + (value % 10ULL));
            value /= 10ULL;
        } while (value > 0 && n < sizeof(tmp));
        while (n > 0) Char(tmp[--n]);
    }

    void Hex64(uint64_t value) noexcept {
        static constexpr char kHex[] = "0123456789abcdef";
        Str("0x");
        for (int shift = 60; shift >= 0; shift -= 4) {
            Char(kHex[(value >> shift) & 0xFULL]);
        }
    }

    void Dec2(size_t value) noexcept {
        Char(static_cast<char>('0' + ((value / 10) % 10)));
        Char(static_cast<char>('0' + (value % 10)));
    }

private:
    int fd_;
    char buf_[2048] = {};
    size_t pos_ = 0;
};

const char* SignalName(int sig) noexcept {
    switch (sig) {
        case SIGSEGV: return "SIGSEGV";
        case SIGBUS: return "SIGBUS";
        case SIGABRT: return "SIGABRT";
        case SIGILL: return "SIGILL";
        case SIGFPE: return "SIGFPE";
        case SIGTRAP: return "SIGTRAP";
        default: return "UNKNOWN";
    }
}

const char* SignalCodeName(int sig, int code) noexcept {
    if (sig == SIGSEGV) {
        if (code == SEGV_MAPERR) return "SEGV_MAPERR";
        if (code == SEGV_ACCERR) return "SEGV_ACCERR";
    } else if (sig == SIGBUS) {
        if (code == BUS_ADRALN) return "BUS_ADRALN";
        if (code == BUS_ADRERR) return "BUS_ADRERR";
    } else if (sig == SIGILL) {
        if (code == ILL_ILLOPC) return "ILL_ILLOPC";
        if (code == ILL_ILLOPN) return "ILL_ILLOPN";
    }
    if (code == SI_TKILL) return "SI_TKILL";
    if (code == SI_USER) return "SI_USER";
    return "SI_OTHER";
}

bool ParseHexField(const char*& p, const char* end, uint64_t& out) noexcept {
    uint64_t val = 0;
    bool any = false;
    while (p < end) {
        const char c = *p;
        uint64_t d = 0;
        if (c >= '0' && c <= '9') d = static_cast<uint64_t>(c - '0');
        else if (c >= 'a' && c <= 'f') d = static_cast<uint64_t>(c - 'a' + 10);
        else if (c >= 'A' && c <= 'F') d = static_cast<uint64_t>(c - 'A' + 10);
        else break;
        val = (val << 4) | d;
        any = true;
        ++p;
    }
    out = val;
    return any;
}

bool ParseMapsLine(const char* line, size_t len, MapsLine& out) noexcept {
    const char* p = line;
    const char* end = line + len;
    if (!ParseHexField(p, end, out.start) || p >= end || *p != '-') return false;
    ++p;
    if (!ParseHexField(p, end, out.end) || p >= end || *p != ' ') return false;
    ++p;
    if (p + 4 >= end) return false;
    out.readable = (p[0] == 'r');
    while (p < end && *p != ' ') ++p;
    while (p < end && *p == ' ') ++p;
    if (!ParseHexField(p, end, out.offset)) return false;
    for (int col = 0; col < 2; ++col) {
        while (p < end && *p == ' ') ++p;
        while (p < end && *p != ' ') ++p;
    }
    while (p < end && *p == ' ') ++p;
    out.path = (p < end) ? p : nullptr;
    out.path_len = (p < end) ? static_cast<size_t>(end - p) : 0;
    return true;
}

template <typename Fn>
void ScanProcSelfMaps(Fn&& on_line) noexcept {
    const long fd = modlab_raw_syscall6(
        __NR_openat, AT_FDCWD, reinterpret_cast<long>("/proc/self/maps"),
        O_RDONLY | O_CLOEXEC, 0, 0, 0);
    if (fd < 0) return;
    char read_buf[2048];
    char line_buf[512];
    size_t line_len = 0;
    while (true) {
        const long n = modlab_raw_syscall6(
            __NR_read, fd, reinterpret_cast<long>(read_buf), sizeof(read_buf), 0, 0, 0);
        if (n <= 0) break;
        for (long i = 0; i < n; ++i) {
            const char c = read_buf[i];
            if (c == '\n') {
                MapsLine parsed;
                if (ParseMapsLine(line_buf, line_len, parsed) && !on_line(parsed)) {
                    modlab_raw_syscall6(__NR_close, fd, 0, 0, 0, 0, 0);
                    return;
                }
                line_len = 0;
            } else if (line_len + 1 < sizeof(line_buf)) {
                line_buf[line_len++] = c;
            }
        }
    }
    modlab_raw_syscall6(__NR_close, fd, 0, 0, 0, 0, 0);
}

uint64_t StripPacBits(uint64_t addr) noexcept {
#if defined(__aarch64__)
    // ARM64 XPACLRI (hint #7): strips hardware PAC bits from x30 on ARMv8.3+/ARMv9 CPUs
    // and executes as a single-cycle NOP on CPUs without FEAT_PAuth.
    register uint64_t x30 asm("x30") = addr;
    asm volatile("hint #7" : "+r"(x30));
    return x30;
#else
    return addr;
#endif
}

void BuildCrashFilePath(
    const NativeCrashMetadataStorage& meta, char* out, size_t out_size, int64_t epoch_ms) noexcept {
    size_t pos = 0;
    auto append = [&](const char* s) {
        while (s != nullptr && *s != '\0' && pos + 1 < out_size) out[pos++] = *s++;
    };
    append(meta.logs_dir);
    if (pos > 0 && out[pos - 1] != '/' && pos + 1 < out_size) out[pos++] = '/';
    append("native_crash_");
    append(meta.sanitized_pkg);
    if (pos + 1 < out_size) out[pos++] = '_';
    char digits[24];
    size_t d = 0;
    uint64_t v = (epoch_ms > 0) ? static_cast<uint64_t>(epoch_ms) : 0ULL;
    do {
        digits[d++] = static_cast<char>('0' + (v % 10ULL));
        v /= 10ULL;
    } while (v > 0 && d < sizeof(digits));
    while (d > 0 && pos + 1 < out_size) out[pos++] = digits[--d];
    append(".log");
    out[pos] = '\0';
}

#if defined(__aarch64__)
void WriteArm64ContextAndBacktrace(SafeWriter& w, const ucontext_t* uc) noexcept {
    const uint64_t pc = StripPacBits(uc->uc_mcontext.pc);
    const uint64_t lr = StripPacBits(uc->uc_mcontext.regs[30]);
    const uint64_t sp = uc->uc_mcontext.sp;
    const uint64_t fp = uc->uc_mcontext.regs[29];
    w.Line("--- ARM64 Registers ---");
    w.Str("pc="); w.Hex64(pc); w.Str(" lr="); w.Hex64(lr);
    w.Str(" sp="); w.Hex64(sp); w.Str(" fp="); w.Hex64(fp);
    w.Str(" pstate="); w.Hex64(uc->uc_mcontext.pstate); w.Char('\n');
    for (int i = 0; i < 8; ++i) {
        w.Str("x"); w.Dec(i); w.Str("="); w.Hex64(uc->uc_mcontext.regs[i]);
        w.Char((i == 3 || i == 7) ? '\n' : ' ');
    }

    uint64_t stack_start = 0;
    uint64_t stack_end = 0;
    ScanProcSelfMaps([&](const MapsLine& m) -> bool {
        if (m.readable && sp >= m.start && sp < m.end) {
            stack_start = m.start;
            stack_end = m.end;
            return false;
        }
        return true;
    });

    uint64_t frames[kMaxFrames] = {};
    size_t frame_count = 0;
    if (pc != 0) frames[frame_count++] = pc;
    if (lr != 0 && lr != pc && frame_count < kMaxFrames) frames[frame_count++] = lr;
    uint64_t cur_fp = fp;
    uint64_t prev_fp = 0;
    while (frame_count < kMaxFrames && stack_end > stack_start &&
           cur_fp >= sp && cur_fp >= stack_start && cur_fp + 16ULL <= stack_end &&
           (cur_fp & 0x7ULL) == 0ULL && cur_fp > prev_fp) {
        const auto* pair = reinterpret_cast<const uint64_t*>(cur_fp);
        const uint64_t next_fp = pair[0];
        const uint64_t saved_lr = StripPacBits(pair[1]);
        if (saved_lr != 0) frames[frame_count++] = saved_lr;
        prev_fp = cur_fp;
        cur_fp = next_fp;
    }

    FrameSymbol syms[kMaxFrames] = {};
    ScanProcSelfMaps([&](const MapsLine& m) -> bool {
        for (size_t i = 0; i < frame_count; ++i) {
            if (!syms[i].resolved && frames[i] >= m.start && frames[i] < m.end) {
                syms[i].resolved = true;
                syms[i].vma_start = m.start;
                syms[i].file_offset = m.offset;
                const size_t n = m.path_len < (kPathBufLen - 1) ? m.path_len : (kPathBufLen - 1);
                for (size_t k = 0; k < n; ++k) syms[i].path[k] = m.path[k];
                syms[i].path[n] = '\0';
            }
        }
        return true;
    });

    w.Line("--- Backtrace (FP unwind) ---");
    for (size_t i = 0; i < frame_count; ++i) {
        w.Str("#"); w.Dec2(i); w.Str(" pc ");
        if (syms[i].resolved) {
            const uint64_t rel = (frames[i] - syms[i].vma_start) + syms[i].file_offset;
            w.Hex64(rel);
            w.Str(" ");
            w.Str(syms[i].path[0] != '\0' ? syms[i].path : "<anonymous>");
            w.Str(" (abs "); w.Hex64(frames[i]); w.Line(")");
        } else {
            w.Hex64(frames[i]); w.Line(" <unmapped>");
        }
    }
}
#endif

}  // namespace

void WriteNativeCrashDump(
    const NativeCrashMetadataStorage& meta,
    int sig,
    const siginfo_t* info,
    const void* ucontext_raw) noexcept {
    struct timespec ts {};
    modlab_raw_syscall6(__NR_clock_gettime, CLOCK_REALTIME, reinterpret_cast<long>(&ts), 0, 0, 0, 0);
    const int64_t epoch_ms = static_cast<int64_t>(ts.tv_sec) * 1000LL + (ts.tv_nsec / 1000000LL);
    const long pid = modlab_raw_syscall6(__NR_getpid, 0, 0, 0, 0, 0, 0);
    const long tid = modlab_raw_syscall6(__NR_gettid, 0, 0, 0, 0, 0, 0);

    char path[512];
    BuildCrashFilePath(meta, path, sizeof(path), epoch_ms);
    const long fd = modlab_raw_syscall6(
        __NR_openat, AT_FDCWD, reinterpret_cast<long>(path),
        O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600, 0, 0);
    if (fd < 0) return;

    SafeWriter w(static_cast<int>(fd));
    w.Line("=== ModLab Guest Native Signal Crash ===");
    w.Str("Timestamp(epochMs): "); w.Dec(epoch_ms); w.Char('\n');
    w.Str("Signal: "); w.Str(SignalName(sig)); w.Str(" ("); w.Dec(sig); w.Str(")");
    const int si_code = info != nullptr ? info->si_code : 0;
    const uint64_t fault_addr = info != nullptr ? reinterpret_cast<uintptr_t>(info->si_addr) : 0ULL;
    w.Str(" | si_code: "); w.Dec(si_code); w.Str(" ("); w.Str(SignalCodeName(sig, si_code)); w.Str(")");
    w.Str(" | fault_addr: "); w.Hex64(fault_addr); w.Char('\n');
    w.Str("Package: "); w.Str(meta.package_name);
    w.Str(" (v"); w.Str(meta.version_name); w.Str(", code="); w.Dec(meta.version_code); w.Line(")");
    w.Str("UserId: "); w.Dec(meta.user_id);
    w.Str(" | Slot: :p"); w.Dec(meta.slot_index);
    w.Str(" | Process: "); w.Line(meta.process_name);
    w.Str("PID: "); w.Dec(pid); w.Str(" | TID: "); w.Dec(tid); w.Char('\n');

#if defined(__aarch64__)
    if (ucontext_raw != nullptr) {
        WriteArm64ContextAndBacktrace(w, static_cast<const ucontext_t*>(ucontext_raw));
    }
#else
    (void)ucontext_raw;
#endif
    w.Flush();
    modlab_raw_syscall6(__NR_close, fd, 0, 0, 0, 0, 0);
}

}  // namespace modlab::nativeio
