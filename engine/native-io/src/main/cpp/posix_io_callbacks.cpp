#include "posix_io_callbacks.h"

#include "guest_mount_identity.h"
#include "hook_errno_guard.h"
#include "path_redirector.h"
#include "plt_hook_backend.h"
#include "posix_syscall_hook.h"
#include "proc_virtualizer.h"

#include <array>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <limits.h>
#include <sys/stat.h>
#include <sys/statvfs.h>
#include <unistd.h>

namespace modlab::nativeio {

namespace {

bool HasOpenModeFlag(int flags) noexcept {
#ifdef O_TMPFILE
    return (flags & O_CREAT) != 0 || (flags & O_TMPFILE) == O_TMPFILE;
#else
    return (flags & O_CREAT) != 0;
#endif
}

template <typename OpenFn>
int HandleOpenWithProcStealth(const char* path, int flags, OpenFn&& open_call) {
    ProcFileKind proc_kind = ProcFileKind::kNone;
    if ((flags & O_ACCMODE) == O_RDONLY && GetProcVirtualizer().MatchProcFile(path, proc_kind)) {
        const int real_fd = open_call(path);
        return real_fd >= 0 ? GetProcVirtualizer().VirtualizeOpenedFd(real_fd, proc_kind, path) : real_fd;
    }
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    return open_call(target);
}

int HookOpen(const char* path, int flags, ...) {
    PltCallScope scope(__builtin_return_address(0));
    mode_t mode = 0;
    const bool has_mode = HasOpenModeFlag(flags);
    if (has_mode) {
        va_list args;
        va_start(args, flags);
        mode = static_cast<mode_t>(va_arg(args, unsigned int));
        va_end(args);
    }
    SuccessErrnoGuard errno_guard;
    const int result = HandleOpenWithProcStealth(path, flags, [&](const char* target) {
        return has_mode ? CallOriginal(&HookOpen, target, flags, mode) : CallOriginal(&HookOpen, target, flags);
    });
    errno_guard.MarkSuccess(result >= 0);
    return result;
}

int HookOpen64(const char* path, int flags, ...) {
    PltCallScope scope(__builtin_return_address(0));
    mode_t mode = 0;
    const bool has_mode = HasOpenModeFlag(flags);
    if (has_mode) {
        va_list args;
        va_start(args, flags);
        mode = static_cast<mode_t>(va_arg(args, unsigned int));
        va_end(args);
    }
    SuccessErrnoGuard errno_guard;
    const int result = HandleOpenWithProcStealth(path, flags, [&](const char* target) {
        return has_mode ? CallOriginal(&HookOpen64, target, flags, mode) : CallOriginal(&HookOpen64, target, flags);
    });
    errno_guard.MarkSuccess(result >= 0);
    return result;
}

int HookOpen2(const char* path, int flags) {
    PltCallScope scope(__builtin_return_address(0));
    SuccessErrnoGuard errno_guard;
    const int result = HandleOpenWithProcStealth(path, flags, [&](const char* target) {
        return CallOriginal(&HookOpen2, target, flags);
    });
    errno_guard.MarkSuccess(result >= 0);
    return result;
}

int HookOpenat(int dirfd, const char* path, int flags, ...) {
    PltCallScope scope(__builtin_return_address(0));
    mode_t mode = 0;
    const bool has_mode = HasOpenModeFlag(flags);
    if (has_mode) {
        va_list args;
        va_start(args, flags);
        mode = static_cast<mode_t>(va_arg(args, unsigned int));
        va_end(args);
    }
    SuccessErrnoGuard errno_guard;
    const int result = HandleOpenWithProcStealth(path, flags, [&](const char* target) {
        return has_mode ? CallOriginal(&HookOpenat, dirfd, target, flags, mode)
                        : CallOriginal(&HookOpenat, dirfd, target, flags);
    });
    errno_guard.MarkSuccess(result >= 0);
    return result;
}

int HookOpenat64(int dirfd, const char* path, int flags, ...) {
    PltCallScope scope(__builtin_return_address(0));
    mode_t mode = 0;
    const bool has_mode = HasOpenModeFlag(flags);
    if (has_mode) {
        va_list args;
        va_start(args, flags);
        mode = static_cast<mode_t>(va_arg(args, unsigned int));
        va_end(args);
    }
    SuccessErrnoGuard errno_guard;
    const int result = HandleOpenWithProcStealth(path, flags, [&](const char* target) {
        return has_mode ? CallOriginal(&HookOpenat64, dirfd, target, flags, mode)
                        : CallOriginal(&HookOpenat64, dirfd, target, flags);
    });
    errno_guard.MarkSuccess(result >= 0);
    return result;
}

FILE* HookFopen(const char* path, const char* mode) {
    PltCallScope scope(__builtin_return_address(0));
    SuccessErrnoGuard errno_guard;
    ProcFileKind proc_kind = ProcFileKind::kNone;
    FILE* result = nullptr;
    if (mode != nullptr && mode[0] == 'r' && GetProcVirtualizer().MatchProcFile(path, proc_kind)) {
        FILE* real_fp = CallOriginal(&HookFopen, path, mode);
        result = real_fp != nullptr ? GetProcVirtualizer().VirtualizeOpenedFile(real_fp, proc_kind, mode, path) : nullptr;
    } else {
        ResolvedPath resolved;
        const char* target = GetPathRedirector().Redirect(path, resolved);
        result = CallOriginal(&HookFopen, target, mode);
    }
    errno_guard.MarkSuccess(result != nullptr);
    return result;
}

int HookClose(int fd) {
    PltCallScope scope(__builtin_return_address(0));
    if (fd >= 0) {
        GetProcVirtualizer().OnFdClosed(fd);
    }
    return CallOriginal(&HookClose, fd);
}

int HookAccess(const char* path, int mode) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    return CallOriginal(&HookAccess, target, mode);
}

int HookFaccessat(int dirfd, const char* path, int mode, int flags) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    return CallOriginal(&HookFaccessat, dirfd, target, mode, flags);
}

int HookStat(const char* path, struct stat* statbuf) {
    PltCallScope scope(__builtin_return_address(0));
    SuccessErrnoGuard errno_guard;
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    const int result = CallOriginal(&HookStat, target, statbuf);
    if (result == 0 && resolved.IsRedirected()) {
        ApplyGuestMountDeviceToStat(path, statbuf);
    }
    errno_guard.MarkSuccess(result == 0);
    return result;
}

int HookStat64(const char* path, struct stat64* statbuf) {
    PltCallScope scope(__builtin_return_address(0));
    SuccessErrnoGuard errno_guard;
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    const int result = CallOriginal(&HookStat64, target, statbuf);
    if (result == 0 && resolved.IsRedirected()) {
        ApplyGuestMountDeviceToStat64(path, statbuf);
    }
    errno_guard.MarkSuccess(result == 0);
    return result;
}

int HookLstat(const char* path, struct stat* statbuf) {
    PltCallScope scope(__builtin_return_address(0));
    SuccessErrnoGuard errno_guard;
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    const int result = CallOriginal(&HookLstat, target, statbuf);
    if (result == 0 && resolved.IsRedirected()) {
        ApplyGuestMountDeviceToStat(path, statbuf);
    }
    errno_guard.MarkSuccess(result == 0);
    return result;
}

int HookLstat64(const char* path, struct stat64* statbuf) {
    PltCallScope scope(__builtin_return_address(0));
    SuccessErrnoGuard errno_guard;
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    const int result = CallOriginal(&HookLstat64, target, statbuf);
    if (result == 0 && resolved.IsRedirected()) {
        ApplyGuestMountDeviceToStat64(path, statbuf);
    }
    errno_guard.MarkSuccess(result == 0);
    return result;
}

int HookFstatat(int dirfd, const char* path, struct stat* statbuf, int flags) {
    PltCallScope scope(__builtin_return_address(0));
    SuccessErrnoGuard errno_guard;
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    const int result = CallOriginal(&HookFstatat, dirfd, target, statbuf, flags);
    if (result == 0 && resolved.IsRedirected()) {
        ApplyGuestMountDeviceToStat(path, statbuf);
    }
    errno_guard.MarkSuccess(result == 0);
    return result;
}

int HookFstatat64(int dirfd, const char* path, struct stat64* statbuf, int flags) {
    PltCallScope scope(__builtin_return_address(0));
    SuccessErrnoGuard errno_guard;
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    const int result = CallOriginal(&HookFstatat64, dirfd, target, statbuf, flags);
    if (result == 0 && resolved.IsRedirected()) {
        ApplyGuestMountDeviceToStat64(path, statbuf);
    }
    errno_guard.MarkSuccess(result == 0);
    return result;
}

int HookStatx(int dirfd, const char* path, int flags, unsigned int mask, struct statx* statxbuf) {
    PltCallScope scope(__builtin_return_address(0));
    SuccessErrnoGuard errno_guard;
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    const int result = CallOriginal(&HookStatx, dirfd, target, flags, mask, statxbuf);
    if (result == 0 && resolved.IsRedirected()) {
        ApplyGuestMountDeviceToStatx(path, statxbuf);
    }
    errno_guard.MarkSuccess(result == 0);
    return result;
}

int HookStatvfs(const char* path, struct statvfs* buf) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    return CallOriginal(&HookStatvfs, target, buf);
}

int HookStatvfs64(const char* path, struct statvfs64* buf) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    return CallOriginal(&HookStatvfs64, target, buf);
}

int HookUnlink(const char* path) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    return CallOriginal(&HookUnlink, target);
}

int HookRemove(const char* path) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    return CallOriginal(&HookRemove, target);
}

int HookRmdir(const char* path) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    return CallOriginal(&HookRmdir, target);
}

int HookUnlinkat(int dirfd, const char* path, int flags) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    return CallOriginal(&HookUnlinkat, dirfd, target, flags);
}

int HookRename(const char* oldpath, const char* newpath) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved_old;
    ResolvedPath resolved_new;
    const char* target_old = GetPathRedirector().Redirect(oldpath, resolved_old);
    const char* target_new = GetPathRedirector().Redirect(newpath, resolved_new);
    return CallOriginal(&HookRename, target_old, target_new);
}

int HookRenameat(int olddirfd, const char* oldpath, int newdirfd, const char* newpath) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved_old;
    ResolvedPath resolved_new;
    const char* target_old = GetPathRedirector().Redirect(oldpath, resolved_old);
    const char* target_new = GetPathRedirector().Redirect(newpath, resolved_new);
    return CallOriginal(&HookRenameat, olddirfd, target_old, newdirfd, target_new);
}

int HookRenameat2(int olddirfd, const char* oldpath, int newdirfd, const char* newpath, unsigned int flags) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved_old;
    ResolvedPath resolved_new;
    const char* target_old = GetPathRedirector().Redirect(oldpath, resolved_old);
    const char* target_new = GetPathRedirector().Redirect(newpath, resolved_new);
    return CallOriginal(&HookRenameat2, olddirfd, target_old, newdirfd, target_new, flags);
}

ssize_t HookReadlink(const char* path, char* buf, size_t bufsiz) {
    PltCallScope scope(__builtin_return_address(0));
    SuccessErrnoGuard errno_guard;
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    const ssize_t len = CallOriginal(&HookReadlink, target, buf, bufsiz);
    const ssize_t result = GetProcVirtualizer().RewriteReadlinkResult(path, buf, bufsiz, len);
    errno_guard.MarkSuccess(result >= 0);
    return result;
}

ssize_t HookReadlinkat(int dirfd, const char* path, char* buf, size_t bufsiz) {
    PltCallScope scope(__builtin_return_address(0));
    SuccessErrnoGuard errno_guard;
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    const ssize_t len = CallOriginal(&HookReadlinkat, dirfd, target, buf, bufsiz);
    const ssize_t result = GetProcVirtualizer().RewriteReadlinkResult(path, buf, bufsiz, len);
    errno_guard.MarkSuccess(result >= 0);
    return result;
}

char* HookRealpath(const char* path, char* resolved_path) {
    PltCallScope scope(__builtin_return_address(0));
    SuccessErrnoGuard errno_guard;
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    char* result = CallOriginal(&HookRealpath, target, resolved_path);
    if (result != nullptr && GetProcVirtualizer().IsEnabled()) {
        const size_t orig_len = std::strlen(result);
        const size_t max_len = (resolved_path != nullptr) ? (PATH_MAX - 1) : orig_len;
        const ssize_t new_len = GetProcVirtualizer().RewriteReadlinkResult(
            nullptr, result, max_len, static_cast<ssize_t>(orig_len));
        if (new_len >= 0 && static_cast<size_t>(new_len) <= max_len) {
            result[new_len] = '\0';
        }
    }
    errno_guard.MarkSuccess(result != nullptr);
    return result;
}

int HookMkdir(const char* path, mode_t mode) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    return CallOriginal(&HookMkdir, target, mode);
}

int HookMkdirat(int dirfd, const char* path, mode_t mode) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    return CallOriginal(&HookMkdirat, dirfd, target, mode);
}

int HookChmod(const char* path, mode_t mode) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    return CallOriginal(&HookChmod, target, mode);
}

int HookFchmodat(int dirfd, const char* path, mode_t mode, int flags) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(path, resolved);
    return CallOriginal(&HookFchmodat, dirfd, target, mode, flags);
}

DIR* HookOpendir(const char* name) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(name, resolved);
    return CallOriginal(&HookOpendir, target);
}

int HookExecve(const char* pathname, char* const argv[], char* const envp[]) {
    PltCallScope scope(__builtin_return_address(0));
    ResolvedPath resolved;
    const char* target = GetPathRedirector().Redirect(pathname, resolved);
    return CallOriginal(&HookExecve, target, argv, envp);
}

const std::array<SymbolHookSpec, kPosixHookSpecCount> kHookSpecs{{
    {"open", reinterpret_cast<void*>(&HookOpen)},
    {"open64", reinterpret_cast<void*>(&HookOpen64)},
    {"__open_2", reinterpret_cast<void*>(&HookOpen2)},
    {"openat", reinterpret_cast<void*>(&HookOpenat)},
    {"openat64", reinterpret_cast<void*>(&HookOpenat64)},
    {"__openat_2", reinterpret_cast<void*>(&HookOpenat2Fortify)},
    {"fopen", reinterpret_cast<void*>(&HookFopen)},
    {"fopen64", reinterpret_cast<void*>(&HookFopen64)},
    {"close", reinterpret_cast<void*>(&HookClose)},
    {"access", reinterpret_cast<void*>(&HookAccess)},
    {"faccessat", reinterpret_cast<void*>(&HookFaccessat)},
    {"stat", reinterpret_cast<void*>(&HookStat)},
    {"stat64", reinterpret_cast<void*>(&HookStat64)},
    {"lstat", reinterpret_cast<void*>(&HookLstat)},
    {"lstat64", reinterpret_cast<void*>(&HookLstat64)},
    {"fstatat", reinterpret_cast<void*>(&HookFstatat)},
    {"fstatat64", reinterpret_cast<void*>(&HookFstatat64)},
    {"statx", reinterpret_cast<void*>(&HookStatx)},
    {"statvfs", reinterpret_cast<void*>(&HookStatvfs)},
    {"statvfs64", reinterpret_cast<void*>(&HookStatvfs64)},
    {"statfs", reinterpret_cast<void*>(&HookStatfs)},
    {"statfs64", reinterpret_cast<void*>(&HookStatfs64)},
    {"unlink", reinterpret_cast<void*>(&HookUnlink)},
    {"remove", reinterpret_cast<void*>(&HookRemove)},
    {"rmdir", reinterpret_cast<void*>(&HookRmdir)},
    {"unlinkat", reinterpret_cast<void*>(&HookUnlinkat)},
    {"rename", reinterpret_cast<void*>(&HookRename)},
    {"renameat", reinterpret_cast<void*>(&HookRenameat)},
    {"renameat2", reinterpret_cast<void*>(&HookRenameat2)},
    {"readlink", reinterpret_cast<void*>(&HookReadlink)},
    {"readlinkat", reinterpret_cast<void*>(&HookReadlinkat)},
    {"realpath", reinterpret_cast<void*>(&HookRealpath)},
    {"mkdir", reinterpret_cast<void*>(&HookMkdir)},
    {"mkdirat", reinterpret_cast<void*>(&HookMkdirat)},
    {"chmod", reinterpret_cast<void*>(&HookChmod)},
    {"fchmodat", reinterpret_cast<void*>(&HookFchmodat)},
    {"opendir", reinterpret_cast<void*>(&HookOpendir)},
    {"execve", reinterpret_cast<void*>(&HookExecve)},
    {"syscall", reinterpret_cast<void*>(&HookSyscall)},
}};

}  // namespace

const SymbolHookSpec* GetPosixHookSpecs() noexcept {
    return kHookSpecs.data();
}

}  // namespace modlab::nativeio

