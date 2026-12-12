#pragma once

#include <cstddef>

namespace modlab::nativeio {

struct SymbolHookSpec {
    const char* symbol_name;
    void* replacement;
};

constexpr std::size_t kPosixHookSpecCount = 32;

const SymbolHookSpec* GetPosixHookSpecs() noexcept;

}  // namespace modlab::nativeio
