#include "proc_maps_protector.h"

#include <algorithm>
#include <cerrno>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <string>
#include <string_view>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <unistd.h>

namespace modlab::nativeio {

namespace {

bool ParseMapsLine(std::string_view line, MemoryRegion& out) noexcept {
    const std::size_t dash = line.find('-');
    if (dash == std::string_view::npos || dash == 0) {
        return false;
    }
    const std::size_t space = line.find(' ', dash + 1);
    if (space == std::string_view::npos || space + 4 >= line.size()) {
        return false;
    }

    char start_buf[32];
    char end_buf[32];
    const std::size_t start_len = dash;
    const std::size_t end_len = space - (dash + 1);
    if (start_len >= sizeof(start_buf) || end_len == 0 || end_len >= sizeof(end_buf)) {
        return false;
    }
    std::memcpy(start_buf, line.data(), start_len);
    start_buf[start_len] = '\0';
    std::memcpy(end_buf, line.data() + dash + 1, end_len);
    end_buf[end_len] = '\0';

    char* end_ptr1 = nullptr;
    char* end_ptr2 = nullptr;
    const unsigned long long start_val = std::strtoull(start_buf, &end_ptr1, 16);
    const unsigned long long end_val = std::strtoull(end_buf, &end_ptr2, 16);
    if (end_ptr1 == start_buf || end_ptr2 == end_buf || end_val <= start_val) {
        return false;
    }

    int prot = PROT_NONE;
    if (line[space + 1] == 'r') {
        prot |= PROT_READ;
    }
    if (line[space + 2] == 'w') {
        prot |= PROT_WRITE;
    }
    if (line[space + 3] == 'x') {
        prot |= PROT_EXEC;
    }

    out.start = static_cast<std::uintptr_t>(start_val);
    out.end = static_cast<std::uintptr_t>(end_val);
    out.prot = prot;
    return true;
}

}  // namespace

std::size_t QuerySystemPageSize() noexcept {
    const long raw_page = sysconf(_SC_PAGESIZE);
    return raw_page > 0 ? static_cast<std::size_t>(raw_page) : 4096U;
}

std::vector<MemoryRegion> ReadProcessMemoryMaps() noexcept {
    std::vector<MemoryRegion> regions;
    const int fd = static_cast<int>(syscall(SYS_openat, AT_FDCWD, "/proc/self/maps", O_RDONLY | O_CLOEXEC, 0));
    if (fd < 0) {
        return regions;
    }
    try {
        std::string content;
        content.reserve(65536);
        char buf[8192];
        for (;;) {
            const ssize_t n = static_cast<ssize_t>(syscall(SYS_read, fd, buf, sizeof(buf)));
            if (n < 0 && errno == EINTR) {
                continue;
            }
            if (n <= 0) {
                break;
            }
            content.append(buf, static_cast<std::size_t>(n));
        }
        syscall(SYS_close, fd);

        std::size_t pos = 0;
        while (pos < content.size()) {
            const std::size_t nl = content.find('\n', pos);
            const std::size_t end = (nl == std::string::npos) ? content.size() : nl;
            MemoryRegion region;
            if (ParseMapsLine(std::string_view(content.data() + pos, end - pos), region)) {
                regions.push_back(region);
            }
            pos = (nl == std::string::npos) ? content.size() : (nl + 1);
        }
    } catch (...) {
        syscall(SYS_close, fd);
        regions.clear();
    }
    return regions;
}

const MemoryRegion* FindMemoryRegion(
    const std::vector<MemoryRegion>& regions,
    std::uintptr_t addr,
    std::size_t size) noexcept {
    if (regions.empty()) {
        return nullptr;
    }
    auto it = std::upper_bound(
        regions.begin(),
        regions.end(),
        addr,
        [](std::uintptr_t target, const MemoryRegion& r) { return target < r.end; });
    if (it == regions.end()) {
        return nullptr;
    }
    if (addr >= it->start && (addr + size) <= it->end) {
        return &(*it);
    }
    return nullptr;
}

bool WriteSlotWithExactProtRestore(
    void** slot,
    void* new_value,
    std::size_t page_size,
    const std::vector<MemoryRegion>& regions) noexcept {
    if (slot == nullptr || new_value == nullptr || page_size == 0) {
        return false;
    }
    const auto addr = reinterpret_cast<std::uintptr_t>(slot);
    const MemoryRegion* region = FindMemoryRegion(regions, addr, sizeof(void*));
    if (region == nullptr || (region->prot & PROT_READ) == 0) {
        return false;
    }

    const int orig_prot = region->prot;
    const std::uintptr_t page_start = addr & ~(page_size - 1U);
    const std::uintptr_t page_end = (addr + sizeof(void*) + page_size - 1U) & ~(page_size - 1U);
    if (page_start < region->start || page_end > region->end) {
        return false;
    }
    const std::size_t protect_len = static_cast<std::size_t>(page_end - page_start);
    const int temp_prot = orig_prot | PROT_READ | PROT_WRITE;

    // Always confirm write permission via mprotect before writing so a concurrent RELRO transition cannot SIGSEGV.
    if (mprotect(reinterpret_cast<void*>(page_start), protect_len, temp_prot) != 0) {
        return false;
    }
    __atomic_store_n(slot, new_value, __ATOMIC_RELEASE);
    if ((orig_prot & PROT_WRITE) == 0) {
        mprotect(reinterpret_cast<void*>(page_start), protect_len, orig_prot);
    }
    return true;
}

}  // namespace modlab::nativeio
