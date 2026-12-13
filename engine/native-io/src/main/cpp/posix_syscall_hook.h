#pragma once

#include <cstdio>
#include <sys/statfs.h>

namespace modlab::nativeio {

int HookOpenat2Fortify(int dirfd, const char* path, int flags);
FILE* HookFopen64(const char* path, const char* mode);
int HookStatfs(const char* path, struct statfs* buf);
int HookStatfs64(const char* path, struct statfs64* buf);
long HookSyscall(long number, long a0, long a1, long a2, long a3, long a4, long a5);

}  // namespace modlab::nativeio
