#pragma once

#include "proc_virtualizer.h"

#include <string>
#include <string_view>

namespace modlab::nativeio {

std::string_view CanonicalProcSelfPath(ProcFileKind kind) noexcept;
bool MatchProcSelfOrPidPrefix(std::string_view path, std::string_view& out_rest) noexcept;
bool ParseProcFdNumber(const char* orig_path, int& out_fd) noexcept;

/** Filters and rewrites raw /proc/{maps,smaps,mountinfo,status} content per snapshot rules. */
std::string FilterProcContent(std::string_view raw, ProcFileKind kind, const ProcStealthSnapshot& snap);

}  // namespace modlab::nativeio
