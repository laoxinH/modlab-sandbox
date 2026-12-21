#pragma once

#include "elf_got_patcher.h"

#include <vector>

namespace modlab::nativeio {

/**
 * Appends a targeted LSPLT PLT hook on `android_create_namespace` strictly inside
 * `libnativeloader.so` so dynamic plugin `BaseDexClassLoader` namespaces translate guest-visible
 * library/APK search paths to real sandbox paths without initializing LSPlant.
 */
void AppendNativeLoaderNsHookEntries(std::vector<GotHookEntry>& out) noexcept;

}  // namespace modlab::nativeio
