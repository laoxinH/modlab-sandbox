#pragma once

#include <jni.h>
#include <string>
#include <utility>
#include <vector>

namespace modlab::nativeio::jni {

bool ClearPendingException(JNIEnv* env) noexcept;
int CopyStringArray(JNIEnv* env, jobjectArray array, std::vector<std::string>& out) noexcept;
int CopyOptionalString(JNIEnv* env, jstring str, std::string& out) noexcept;
int CopyStringPairs(
    JNIEnv* env,
    jobjectArray array,
    std::vector<std::pair<std::string, std::string>>& out) noexcept;

}  // namespace modlab::nativeio::jni
