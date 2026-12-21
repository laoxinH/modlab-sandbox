#pragma once

#include <memory>
#include <string>
#include <vector>

namespace modlab::nativeio {

/**
 * Replaces the active `android:isolatedProcess="true"` deny-prefix list.
 * Passing an empty vector disables isolated-process EACCES enforcement with zero hot-path overhead.
 */
int ReplaceIsolatedDenyPrefixes(std::vector<std::string> prefixes) noexcept;

void ConfigureIsolatedUid(int uid) noexcept;

int GetIsolatedUid() noexcept;

void ClearIsolatedDenyPrefixes() noexcept;

/** Lock-free hot-path check returning true if [raw_path] must fail with EACCES. */
bool IsIsolatedDeniedPath(const char* raw_path) noexcept;

/** Loads the normalized deny-prefix snapshot for publishing into seccomp flat memory. */
std::shared_ptr<const std::vector<std::string>> LoadIsolatedDenyPrefixes() noexcept;

}  // namespace modlab::nativeio
