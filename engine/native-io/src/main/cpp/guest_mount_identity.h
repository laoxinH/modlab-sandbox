#pragma once

#include <cstdint>
#include <string_view>
#include <sys/stat.h>

namespace modlab::nativeio {

/** Logical guest mount family used for stat() partition consistency. */
enum class GuestMountFamily : std::uint8_t {
    kNone = 0,
    kData = 1,
    kDeviceData = 2,
    kExternal = 3,
};

/**
 * Captures the real st_dev values of the data and emulated-storage mounts at
 * bootstrap time. Later stat() calls on redirected guest aliases reuse these
 * values so apps see the same partition identity as /proc/self/mountinfo.
 */
void RefreshGuestMountDevices() noexcept;

/** Classifies an absolute guest-visible path by its logical mount family. */
GuestMountFamily ClassifyGuestMountAlias(std::string_view path) noexcept;

/** Returns the captured device for a family, or 0 when unavailable. */
std::uint64_t GuestMountDeviceForFamily(GuestMountFamily family) noexcept;

bool ApplyGuestMountDeviceToStat(const char* raw_path, struct stat* statbuf) noexcept;
bool ApplyGuestMountDeviceToStat64(const char* raw_path, struct stat64* statbuf) noexcept;
bool ApplyGuestMountDeviceToStatx(const char* raw_path, struct statx* statxbuf) noexcept;

}  // namespace modlab::nativeio
