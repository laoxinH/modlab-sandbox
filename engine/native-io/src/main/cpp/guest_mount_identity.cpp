#include "guest_mount_identity.h"

#include <array>
#include <atomic>
#include <charconv>
#include <fcntl.h>
#include <string>
#include <sys/sysmacros.h>
#include <sys/syscall.h>
#include <unistd.h>

namespace modlab::nativeio {

namespace {

constexpr const char* kMountInfoPath = "/proc/self/mountinfo";
constexpr std::size_t kPathBoundary = '/';

std::atomic<std::uint64_t> g_data_dev{0};
std::atomic<std::uint64_t> g_device_data_dev{0};
std::atomic<std::uint64_t> g_external_dev{0};
std::atomic<bool> g_refresh_started{false};

bool HasPathBoundaryPrefix(std::string_view path, std::string_view prefix) noexcept {
    if (path.size() < prefix.size() || path.compare(0, prefix.size(), prefix) != 0) {
        return false;
    }
    return path.size() == prefix.size() || path[prefix.size()] == kPathBoundary;
}

bool ParseDevice(std::string_view token, std::uint64_t& out_dev) noexcept {
    const std::size_t colon = token.find(':');
    if (colon == std::string_view::npos || colon == 0 || colon + 1 >= token.size()) {
        return false;
    }
    unsigned int maj = 0;
    unsigned int min = 0;
    const auto [maj_end, maj_ec] = std::from_chars(token.data(), token.data() + colon, maj);
    const auto [min_end, min_ec] =
        std::from_chars(token.data() + colon + 1, token.data() + token.size(), min);
    if (maj_ec != std::errc() || min_ec != std::errc() || maj_end != token.data() + colon ||
        min_end != token.data() + token.size()) {
        return false;
    }
    out_dev = static_cast<std::uint64_t>(makedev(maj, min));
    return true;
}

std::string_view ReadMountInfoLineField(std::string_view line, std::size_t index) noexcept {
    std::size_t pos = 0;
    for (std::size_t current = 0; current <= index; ++current) {
        while (pos < line.size() && line[pos] == ' ') {
            ++pos;
        }
        if (pos >= line.size()) {
            return {};
        }
        const std::size_t start = pos;
        while (pos < line.size() && line[pos] != ' ') {
            ++pos;
        }
        if (current == index) {
            return line.substr(start, pos - start);
        }
    }
    return {};
}

void ParseMountInfo(std::string_view raw) noexcept {
    std::uint64_t data_dev = 0;
    std::uint64_t device_data_dev = 0;
    std::uint64_t external_dev = 0;
    std::size_t pos = 0;
    while (pos < raw.size()) {
        const std::size_t newline = raw.find('\n', pos);
        const std::size_t end = newline == std::string_view::npos ? raw.size() : newline;
        const std::string_view line = raw.substr(pos, end - pos);
        pos = newline == std::string_view::npos ? raw.size() : newline + 1;

        const std::string_view mountpoint = ReadMountInfoLineField(line, 4);
        if (mountpoint.empty()) {
            continue;
        }
        std::uint64_t dev = 0;
        if (!ParseDevice(ReadMountInfoLineField(line, 2), dev)) {
            continue;
        }

        if (mountpoint == "/data" || mountpoint == "/data/user/0") {
            data_dev = dev;
        } else if (mountpoint == "/data/user_de") {
            device_data_dev = dev;
        } else if (mountpoint == "/storage/emulated" || mountpoint == "/storage/emulated/0" ||
                   mountpoint == "/mnt/user/0/primary") {
            external_dev = dev;
        }
    }
    if (data_dev != 0) {
        g_data_dev.store(data_dev, std::memory_order_release);
    }
    if (device_data_dev != 0) {
        g_device_data_dev.store(device_data_dev, std::memory_order_release);
    }
    if (external_dev != 0) {
        g_external_dev.store(external_dev, std::memory_order_release);
    }
}

}  // namespace

void RefreshGuestMountDevices() noexcept {
    if (g_refresh_started.exchange(true, std::memory_order_acq_rel)) {
        return;
    }

    const int fd = open(kMountInfoPath, O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        return;
    }
    std::string raw;
    raw.reserve(32768);
    std::array<char, 4096> buffer{};
    for (;;) {
        const ssize_t n = read(fd, buffer.data(), buffer.size());
        if (n < 0) {
            break;
        }
        if (n == 0) {
            break;
        }
        raw.append(buffer.data(), static_cast<std::size_t>(n));
    }
    close(fd);
    ParseMountInfo(raw);
}

GuestMountFamily ClassifyGuestMountAlias(std::string_view path) noexcept {
    if (path.empty() || path.front() != '/') {
        return GuestMountFamily::kNone;
    }
    if (HasPathBoundaryPrefix(path, "/storage/emulated") || HasPathBoundaryPrefix(path, "/sdcard") ||
        HasPathBoundaryPrefix(path, "/storage/self/primary") || HasPathBoundaryPrefix(path, "/mnt/sdcard")) {
        return GuestMountFamily::kExternal;
    }
    if (HasPathBoundaryPrefix(path, "/data/user_de")) {
        return GuestMountFamily::kDeviceData;
    }
    if (HasPathBoundaryPrefix(path, "/data/data") || HasPathBoundaryPrefix(path, "/data/user") ||
        HasPathBoundaryPrefix(path, "/data/misc/profiles")) {
        return GuestMountFamily::kData;
    }
    return GuestMountFamily::kNone;
}

std::uint64_t GuestMountDeviceForFamily(GuestMountFamily family) noexcept {
    switch (family) {
        case GuestMountFamily::kData:
            return g_data_dev.load(std::memory_order_acquire);
        case GuestMountFamily::kDeviceData:
            return g_device_data_dev.load(std::memory_order_acquire);
        case GuestMountFamily::kExternal:
            return g_external_dev.load(std::memory_order_acquire);
        default:
            return 0;
    }
}

bool ApplyGuestMountDeviceToStat(const char* raw_path, struct stat* statbuf) noexcept {
    if (raw_path == nullptr || statbuf == nullptr) {
        return false;
    }
    const GuestMountFamily family = ClassifyGuestMountAlias(raw_path);
    const std::uint64_t dev = GuestMountDeviceForFamily(family);
    if (dev == 0) {
        return false;
    }
    statbuf->st_dev = static_cast<dev_t>(dev);
    return true;
}

bool ApplyGuestMountDeviceToStat64(const char* raw_path, struct stat64* statbuf) noexcept {
    if (raw_path == nullptr || statbuf == nullptr) {
        return false;
    }
    const GuestMountFamily family = ClassifyGuestMountAlias(raw_path);
    const std::uint64_t dev = GuestMountDeviceForFamily(family);
    if (dev == 0) {
        return false;
    }
    statbuf->st_dev = static_cast<dev_t>(dev);
    return true;
}

bool ApplyGuestMountDeviceToStatx(const char* raw_path, struct statx* statxbuf) noexcept {
    if (raw_path == nullptr || statxbuf == nullptr) {
        return false;
    }
    const GuestMountFamily family = ClassifyGuestMountAlias(raw_path);
    const std::uint64_t dev = GuestMountDeviceForFamily(family);
    if (dev == 0) {
        return false;
    }
    statxbuf->stx_dev_major = static_cast<std::uint32_t>(major(dev));
    statxbuf->stx_dev_minor = static_cast<std::uint32_t>(minor(dev));
    return true;
}

}  // namespace modlab::nativeio
