#pragma once

#include <jni.h>

#include <type_traits>
#include <utility>

namespace modlab::xposed {

template <typename T>
concept JniLocalObject = std::is_base_of_v<std::remove_pointer_t<_jobject>, std::remove_pointer_t<T>>;

template <JniLocalObject T>
class ScopedLocalRef {
public:
    ScopedLocalRef(JNIEnv* env, T ref) noexcept : env_(env), ref_(ref) {}

    explicit ScopedLocalRef(JNIEnv* env) noexcept : env_(env), ref_(nullptr) {}

    ScopedLocalRef(ScopedLocalRef&& other) noexcept
        : env_(other.env_), ref_(std::exchange(other.ref_, nullptr)) {}

    ScopedLocalRef& operator=(ScopedLocalRef&& other) noexcept {
        if (this != &other) {
            Reset();
            env_ = other.env_;
            ref_ = std::exchange(other.ref_, nullptr);
        }
        return *this;
    }

    ScopedLocalRef(const ScopedLocalRef&) = delete;
    ScopedLocalRef& operator=(const ScopedLocalRef&) = delete;

    ~ScopedLocalRef() noexcept { Reset(); }

    void Reset(T new_ref = nullptr) noexcept {
        if (ref_ != nullptr && env_ != nullptr && ref_ != new_ref) {
            env_->DeleteLocalRef(ref_);
        }
        ref_ = new_ref;
    }

    [[nodiscard]] T Release() noexcept { return std::exchange(ref_, nullptr); }

    [[nodiscard]] T Get() const noexcept { return ref_; }

    explicit operator bool() const noexcept { return ref_ != nullptr; }

private:
    JNIEnv* env_;
    T ref_;
};

class JniLocalFrame {
public:
    JniLocalFrame(JNIEnv* env, jint capacity) noexcept : env_(env), pushed_(false) {
        if (env_ != nullptr) {
            pushed_ = (env_->PushLocalFrame(capacity) == JNI_OK);
        }
    }

    JniLocalFrame(const JniLocalFrame&) = delete;
    JniLocalFrame& operator=(const JniLocalFrame&) = delete;

    ~JniLocalFrame() noexcept {
        if (pushed_ && env_ != nullptr) {
            env_->PopLocalFrame(nullptr);
        }
    }

    [[nodiscard]] bool IsActive() const noexcept { return pushed_; }

    [[nodiscard]] jobject PopWithResult(jobject result) noexcept {
        if (!pushed_ || env_ == nullptr) {
            return result;
        }
        pushed_ = false;
        return env_->PopLocalFrame(result);
    }

private:
    JNIEnv* env_;
    bool pushed_;
};

}  // namespace modlab::xposed
