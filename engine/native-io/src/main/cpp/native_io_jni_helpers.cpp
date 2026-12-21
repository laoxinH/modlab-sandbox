#include "native_io_jni_helpers.h"

#include "native_io_status.h"

#include <cstddef>
#include <new>

namespace modlab::nativeio::jni {

namespace {

template <typename T>
class ScopedLocalRef final {
public:
    ScopedLocalRef(JNIEnv* env, T ref) noexcept : env_(env), ref_(ref) {}
    ~ScopedLocalRef() noexcept {
        if (env_ != nullptr && ref_ != nullptr) {
            env_->DeleteLocalRef(ref_);
        }
    }

    ScopedLocalRef(const ScopedLocalRef&) = delete;
    ScopedLocalRef& operator=(const ScopedLocalRef&) = delete;

    T get() const noexcept { return ref_; }
    explicit operator bool() const noexcept { return ref_ != nullptr; }

private:
    JNIEnv* env_;
    T ref_;
};

class ScopedUtfChars final {
public:
    ScopedUtfChars(JNIEnv* env, jstring str) noexcept : env_(env), str_(str) {
        if (env_ != nullptr && str_ != nullptr) {
            chars_ = env_->GetStringUTFChars(str_, nullptr);
        }
    }

    ~ScopedUtfChars() noexcept {
        if (env_ != nullptr && str_ != nullptr && chars_ != nullptr) {
            env_->ReleaseStringUTFChars(str_, chars_);
        }
    }

    ScopedUtfChars(const ScopedUtfChars&) = delete;
    ScopedUtfChars& operator=(const ScopedUtfChars&) = delete;

    const char* c_str() const noexcept { return chars_; }
    explicit operator bool() const noexcept { return chars_ != nullptr; }

private:
    JNIEnv* env_;
    jstring str_;
    const char* chars_ = nullptr;
};

}  // namespace

bool ClearPendingException(JNIEnv* env) noexcept {
    if (env != nullptr && env->ExceptionCheck() == JNI_TRUE) {
        env->ExceptionClear();
        return true;
    }
    return false;
}

int CopyStringArray(JNIEnv* env, jobjectArray array, std::vector<std::string>& out) noexcept {
    if (array == nullptr) {
        out.clear();
        return kStatusOk;
    }
    try {
        const jsize length = env->GetArrayLength(array);
        if (ClearPendingException(env) || length < 0) {
            return kStatusInvalidArgument;
        }
        out.clear();
        out.reserve(static_cast<std::size_t>(length));
        for (jsize i = 0; i < length; ++i) {
            ScopedLocalRef<jstring> item(env, static_cast<jstring>(env->GetObjectArrayElement(array, i)));
            if (ClearPendingException(env) || !item) {
                return kStatusInvalidArgument;
            }
            ScopedUtfChars utf(env, item.get());
            if (ClearPendingException(env) || !utf) {
                return kStatusOutOfMemory;
            }
            out.emplace_back(utf.c_str());
        }
        return kStatusOk;
    } catch (const std::bad_alloc&) {
        return kStatusOutOfMemory;
    } catch (...) {
        return kStatusRuleSyncFailed;
    }
}

int CopyOptionalString(JNIEnv* env, jstring str, std::string& out) noexcept {
    if (str == nullptr) {
        out.clear();
        return kStatusOk;
    }
    try {
        ScopedUtfChars utf(env, str);
        if (ClearPendingException(env) || !utf) {
            return kStatusOutOfMemory;
        }
        out.assign(utf.c_str());
        return kStatusOk;
    } catch (const std::bad_alloc&) {
        return kStatusOutOfMemory;
    } catch (...) {
        return kStatusRuleSyncFailed;
    }
}

int CopyStringPairs(
    JNIEnv* env,
    jobjectArray array,
    std::vector<std::pair<std::string, std::string>>& out) noexcept {
    std::vector<std::string> flat;
    const int status = CopyStringArray(env, array, flat);
    if (status != kStatusOk) {
        return status;
    }
    if ((flat.size() % 2U) != 0U) {
        return kStatusInvalidArgument;
    }
    try {
        out.clear();
        out.reserve(flat.size() / 2U);
        for (std::size_t i = 0; i < flat.size(); i += 2U) {
            out.emplace_back(std::move(flat[i]), std::move(flat[i + 1U]));
        }
        return kStatusOk;
    } catch (const std::bad_alloc&) {
        return kStatusOutOfMemory;
    } catch (...) {
        return kStatusRuleSyncFailed;
    }
}

}  // namespace modlab::nativeio::jni
