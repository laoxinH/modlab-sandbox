#include "posix_syscall_hook.h"

#include "guest_mount_identity.h"
#include "hook_errno_guard.h"
#include "isolated_deny_policy.h"
#include "path_redirector.h"
#include "plt_hook_backend.h"
#include "proc_virtualizer.h"
#include "seccomp_raw_syscall.h"

#include <cerrno>
#include <cstddef>
#include <cstring>
#include <fcntl.h>
#include <sys/syscall.h>
#include <unistd.h>

#ifndef __NR_openat2
#define __NR_openat2 437
#endif

#ifndef __NR_faccessat2
#define __NR_faccessat2 439
#endif

#ifndef __NR_statx
#define __NR_statx 291
#endif

namespace modlab::nativeio {

namespace {

long RawSyscallWithErrno(long nr, long a0, long a1, long a2, long a3, long a4, long a5) noexcept {
#if defined(__aarch64__)
    const long rc = modlab_raw_syscall6(nr, a0, a1, a2, a3, a4, a5);
    if (rc < 0 && rc > -4096) {
        errno = static_cast<int>(-rc);
        return -1;
    }
    return rc;
#else
    return CallOriginal(&HookSyscall, nr, a0, a1, a2, a3, a4, a5);
#endif
}

const char* ResolveRelativeDirFdPath(int dirfd, const char* raw_path, char* out_buf, std::size_t out_cap) noexcept {
    if (raw_path == nullptr || raw_path[0] == '/' || dirfd == AT_FDCWD || dirfd < 0 || out_cap < 2) {
        return raw_path;
    }
    char link_path[48] = "/proc/self/fd/";
    char digits[16];
    std::size_t n_digits = 0;
    unsigned int v = static_cast<unsigned int>(dirfd);
    do {
        digits[n_digits++] = static_cast<char>('0' + (v % 10U));
        v /= 10U;
    } while (v > 0 && n_digits < sizeof(digits));
    std::size_t pos = 14;
    while (n_digits > 0 && pos + 1 < sizeof(link_path)) {
        link_path[pos++] = digits[--n_digits];
    }
    link_path[pos] = '\0';

    char dir_path[512];
    const long n = modlab_raw_syscall6(
        __NR_readlinkat, AT_FDCWD, reinterpret_cast<long>(link_path),
        reinterpret_cast<long>(dir_path), static_cast<long>(sizeof(dir_path) - 1), 0, 0);
    if (n <= 0 || static_cast<std::size_t>(n) >= sizeof(dir_path) || dir_path[0] != '/') {
        return raw_path;
    }
    dir_path[n] = '\0';
    const std::size_t dlen = static_cast<std::size_t>(n);
    const std::size_t rlen = std::strlen(raw_path);
    if (dlen + 1 + rlen >= out_cap) {
        return raw_path;
    }
    std::memcpy(out_buf, dir_path, dlen);
    std::size_t out_pos = dlen;
    if (out_buf[out_pos - 1] != '/') {
        out_buf[out_pos++] = '/';
    }
    std::memcpy(out_buf + out_pos, raw_path, rlen + 1);
    return out_buf;
}

long HandleSyscallOpenat(long dirfd_arg, long path_arg, long flags_arg, long mode_arg) noexcept {
    const int dirfd = static_cast<int>(dirfd_arg);
    const char* raw_path = reinterpret_cast<const char*>(path_arg);
    const int flags = static_cast<int>(flags_arg);
    char abs_buf[1024];
    const char* lookup_path = ResolveRelativeDirFdPath(dirfd, raw_path, abs_buf, sizeof(abs_buf));
    if (IsIsolatedDeniedPath(lookup_path)) {
        errno = EACCES;
        return -1;
    }
    const long match_dirfd = (lookup_path != raw_path) ? static_cast<long>(AT_FDCWD) : dirfd_arg;

    ProcFileKind proc_kind = ProcFileKind::kNone;
    if ((flags & O_ACCMODE) == O_RDONLY && GetProcVirtualizer().MatchProcFile(lookup_path, proc_kind)) {
        const long real_fd = RawSyscallWithErrno(
            __NR_openat, match_dirfd, reinterpret_cast<long>(lookup_path), flags_arg, mode_arg, 0, 0);
        return real_fd >= 0 ? static_cast<long>(GetProcVirtualizer().VirtualizeOpenedFd(static_cast<int>(real_fd), proc_kind, lookup_path))
                            : real_fd;
    }

    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(lookup_path, resolved);
    const long effective_dirfd = resolved.IsRedirected() ? static_cast<long>(AT_FDCWD) : match_dirfd;
    return RawSyscallWithErrno(__NR_openat, effective_dirfd, reinterpret_cast<long>(target), flags_arg, mode_arg, 0, 0);
}

long HandleSyscallReadlinkat(long dirfd_arg, long path_arg, long buf_arg, long bufsiz_arg) noexcept {
    const int dirfd = static_cast<int>(dirfd_arg);
    const char* raw_path = reinterpret_cast<const char*>(path_arg);
    char* buf = reinterpret_cast<char*>(buf_arg);
    const std::size_t bufsiz = static_cast<std::size_t>(bufsiz_arg);
    char abs_buf[1024];
    const char* lookup_path = ResolveRelativeDirFdPath(dirfd, raw_path, abs_buf, sizeof(abs_buf));
    if (IsIsolatedDeniedPath(lookup_path)) {
        errno = EACCES;
        return -1;
    }
    const long match_dirfd = (lookup_path != raw_path) ? static_cast<long>(AT_FDCWD) : dirfd_arg;

    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(lookup_path, resolved);
    const long effective_dirfd = resolved.IsRedirected() ? static_cast<long>(AT_FDCWD) : match_dirfd;
    const long len = RawSyscallWithErrno(
        __NR_readlinkat, effective_dirfd, reinterpret_cast<long>(target), buf_arg, bufsiz_arg, 0, 0);
    if (len <= 0) {
        return len;
    }
    return static_cast<long>(GetProcVirtualizer().RewriteReadlinkResult(lookup_path, buf, bufsiz, static_cast<ssize_t>(len)));
}

long HandleSyscallSinglePathAt(long nr, long dirfd_arg, long path_arg, long a2, long a3, long a4, long a5) noexcept {
    const int dirfd = static_cast<int>(dirfd_arg);
    const char* raw_path = reinterpret_cast<const char*>(path_arg);
    char abs_buf[1024];
    const char* lookup_path = ResolveRelativeDirFdPath(dirfd, raw_path, abs_buf, sizeof(abs_buf));
    if (IsIsolatedDeniedPath(lookup_path)) {
        errno = EACCES;
        return -1;
    }
    const long match_dirfd = (lookup_path != raw_path) ? static_cast<long>(AT_FDCWD) : dirfd_arg;

    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(lookup_path, resolved);
    const long effective_dirfd = resolved.IsRedirected() ? static_cast<long>(AT_FDCWD) : match_dirfd;
    const long rc = RawSyscallWithErrno(nr, effective_dirfd, reinterpret_cast<long>(target), a2, a3, a4, a5);
    if (rc == 0 && resolved.IsRedirected()) {
        if (nr == __NR_newfstatat) {
            ApplyGuestMountDeviceToStat(lookup_path, reinterpret_cast<struct stat*>(a2));
        } else if (nr == __NR_statx) {
            ApplyGuestMountDeviceToStatx(lookup_path, reinterpret_cast<struct statx*>(a4));
        }
    }
    return rc;
}

long HandleSyscallRenameat(long nr, long olddirfd, long oldpath_arg, long newdirfd, long newpath_arg, long flags) noexcept {
    const char* raw_old = reinterpret_cast<const char*>(oldpath_arg);
    const char* raw_new = reinterpret_cast<const char*>(newpath_arg);
    char abs_old[1024];
    char abs_new[1024];
    const char* lookup_old = ResolveRelativeDirFdPath(static_cast<int>(olddirfd), raw_old, abs_old, sizeof(abs_old));
    const char* lookup_new = ResolveRelativeDirFdPath(static_cast<int>(newdirfd), raw_new, abs_new, sizeof(abs_new));
    if (IsIsolatedDeniedPath(lookup_old) || IsIsolatedDeniedPath(lookup_new)) {
        errno = EACCES;
        return -1;
    }

    ResolvedPath resolved_old;
    ResolvedPath resolved_new;
    const char* target_old = GetPathRedirector().Redirect(lookup_old, resolved_old);
    const char* target_new = GetPathRedirector().Redirect(lookup_new, resolved_new);
    const long eff_old_dirfd = (resolved_old.IsRedirected() || lookup_old != raw_old) ? static_cast<long>(AT_FDCWD) : olddirfd;
    const long eff_new_dirfd = (resolved_new.IsRedirected() || lookup_new != raw_new) ? static_cast<long>(AT_FDCWD) : newdirfd;
    return RawSyscallWithErrno(
        nr, eff_old_dirfd, reinterpret_cast<long>(target_old),
        eff_new_dirfd, reinterpret_cast<long>(target_new), flags, 0);
}

}  // namespace

int HookOpenat2Fortify(int dirfd, const char* path, int flags) {
    PltCallScope scope(__builtin_return_address(0));
    char abs_buf[1024];
    const char* lookup_path = ResolveRelativeDirFdPath(dirfd, path, abs_buf, sizeof(abs_buf));
    if (IsIsolatedDeniedPath(lookup_path)) {
        errno = EACCES;
        return -1;
    }
    const int match_dirfd = (lookup_path != path) ? AT_FDCWD : dirfd;

    SuccessErrnoGuard errno_guard;
    ProcFileKind proc_kind = ProcFileKind::kNone;
    int result;
    if ((flags & O_ACCMODE) == O_RDONLY && GetProcVirtualizer().MatchProcFile(lookup_path, proc_kind)) {
        const int real_fd = CallOriginal(&HookOpenat2Fortify, match_dirfd, lookup_path, flags);
        result = real_fd >= 0 ? GetProcVirtualizer().VirtualizeOpenedFd(real_fd, proc_kind, lookup_path) : real_fd;
    } else {
        ResolvedPath resolved;
        const char* target = GetPathRedirector().Redirect(lookup_path, resolved);
        const int effective_dirfd = resolved.IsRedirected() ? AT_FDCWD : match_dirfd;
        result = CallOriginal(&HookOpenat2Fortify, effective_dirfd, target, flags);
    }
    errno_guard.MarkSuccess(result >= 0);
    return result;
}

FILE* HookFopen64(const char* path, const char* mode) {
    PltCallScope scope(__builtin_return_address(0));
    if (IsIsolatedDeniedPath(path)) {
        errno = EACCES;
        return nullptr;
    }
    SuccessErrnoGuard errno_guard;
    ProcFileKind proc_kind = ProcFileKind::kNone;
    FILE* result = nullptr;
    if (mode != nullptr && mode[0] == 'r' && GetProcVirtualizer().MatchProcFile(path, proc_kind)) {
        FILE* real_fp = CallOriginal(&HookFopen64, path, mode);
        result = real_fp != nullptr ? GetProcVirtualizer().VirtualizeOpenedFile(real_fp, proc_kind, mode, path) : nullptr;
    } else {
        ResolvedPath resolved;
        const char* target = GetPathRedirector().Redirect(path, resolved);
        result = CallOriginal(&HookFopen64, target, mode);
    }
    errno_guard.MarkSuccess(result != nullptr);
    return result;
}

int HookStatfs(const char* path, struct statfs* buf) {
    PltCallScope scope(__builtin_return_address(0));
    if (IsIsolatedDeniedPath(path)) {
        errno = EACCES;
        return -1;
    }
    SuccessErrnoGuard errno_guard;
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    const int result = CallOriginal(&HookStatfs, target, buf);
    errno_guard.MarkSuccess(result == 0);
    return result;
}

int HookStatfs64(const char* path, struct statfs64* buf) {
    PltCallScope scope(__builtin_return_address(0));
    if (IsIsolatedDeniedPath(path)) {
        errno = EACCES;
        return -1;
    }
    SuccessErrnoGuard errno_guard;
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    const int result = CallOriginal(&HookStatfs64, target, buf);
    errno_guard.MarkSuccess(result == 0);
    return result;
}

long HookSyscall(long number, long a0, long a1, long a2, long a3, long a4, long a5) {
    PltCallScope scope(__builtin_return_address(0));
    SuccessErrnoGuard errno_guard;
    long result = -1;
    switch (number) {
        case __NR_openat:
            result = HandleSyscallOpenat(a0, a1, a2, a3);
            break;
        case __NR_readlinkat:
            result = HandleSyscallReadlinkat(a0, a1, a2, a3);
            break;
        case __NR_openat2:
        case __NR_faccessat:
        case __NR_faccessat2:
        case __NR_newfstatat:
        case __NR_statx:
        case __NR_unlinkat:
        case __NR_mkdirat:
        case __NR_fchmodat:
            result = HandleSyscallSinglePathAt(number, a0, a1, a2, a3, a4, a5);
            break;
        case __NR_renameat:
        case __NR_renameat2:
            result = HandleSyscallRenameat(number, a0, a1, a2, a3, a4);
            break;
        case __NR_getuid:
        case __NR_geteuid: {
            const int iso_uid = GetIsolatedUid();
            result = iso_uid > 0 ? static_cast<long>(iso_uid) : CallOriginal(&HookSyscall, number, a0, a1, a2, a3, a4, a5);
            break;
        }
        case __NR_getresuid: {
            const int iso_uid = GetIsolatedUid();
            if (iso_uid > 0) {
                const auto v = static_cast<uid_t>(iso_uid);
                if (a0 != 0) *reinterpret_cast<uid_t*>(a0) = v;
                if (a1 != 0) *reinterpret_cast<uid_t*>(a1) = v;
                if (a2 != 0) *reinterpret_cast<uid_t*>(a2) = v;
                result = 0;
            } else {
                result = CallOriginal(&HookSyscall, number, a0, a1, a2, a3, a4, a5);
            }
            break;
        }
        default:
            result = CallOriginal(&HookSyscall, number, a0, a1, a2, a3, a4, a5);
            break;
    }
    errno_guard.MarkSuccess(result >= 0);
    return result;
}

}  // namespace modlab::nativeio
