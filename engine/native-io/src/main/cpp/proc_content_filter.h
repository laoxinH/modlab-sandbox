#pragma once

#include "proc_virtualizer.h"

#include <string>
#include <string_view>

namespace modlab::nativeio {

std::string_view CanonicalProcSelfPath(ProcFileKind kind) noexcept;
bool MatchProcSelfOrPidPrefix(std::string_view path, std::string_view& out_rest) noexcept;
bool ParseProcFdNumber(const char* orig_path, int& out_fd) noexcept;
bool IsProcMapFilesPath(const char* orig_path) noexcept;
bool IsHostArtOrDexArtifact(std::string_view text, const std::vector<std::string>& hide_tokens) noexcept;

/** Filters and rewrites raw /proc/{maps,smaps,mountinfo,mounts,status,cmdline} content per snapshot rules. */
std::string FilterProcContent(std::string_view raw, ProcFileKind kind, const ProcStealthSnapshot& snap);

}  // namespace modlab::nativeio
