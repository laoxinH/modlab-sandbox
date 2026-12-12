#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

namespace modlab::nativeio {

struct MemoryRegion {
    std::uintptr_t start = 0;
    std::uintptr_t end = 0;
    int prot = 0;
};

std::size_t QuerySystemPageSize() noexcept;
std::vector<MemoryRegion> ReadProcessMemoryMaps() noexcept;
const MemoryRegion* FindMemoryRegion(
    const std::vector<MemoryRegion>& regions,
    std::uintptr_t addr,
    std::size_t size) noexcept;

/**
 * Atomically writes [new_value] into [slot] while preserving the region's exact original
 * protection flags read from /proc/self/maps (never downgrading rw- to r--).
 */
bool WriteSlotWithExactProtRestore(
    void** slot,
    void* new_value,
    std::size_t page_size,
    const std::vector<MemoryRegion>& regions) noexcept;

}  // namespace modlab::nativeio
