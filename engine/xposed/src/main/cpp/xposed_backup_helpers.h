#pragma once

#include <jni.h>

namespace modlab::xposed {

// LSPlant constructs the backup Executable mirror before copying the target ArtMethod into the
// backup slot, leaving Java-cached `declaringClass` and `accessFlags` stale (pointing at the
// generated static hooker stub class). Syncing those fields from the real target mirror ensures
// Java-side reflection consumers observe accurate metadata for the backup Executable.
bool SyncBackupExecutableMetadata(JNIEnv* env, jobject backup_method,
                                  jobject target_method) noexcept;

}  // namespace modlab::xposed
