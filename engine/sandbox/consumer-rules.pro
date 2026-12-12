# Keep pre-declared Stub components (P0..P15) and runtime hooks referenced from AndroidManifest & Binder proxies.
-keep class com.modlab.sandbox.engine.sandbox.stub.** { *; }
-keep interface com.modlab.sandbox.engine.sandbox.stub.** { *; }

# Keep host-process IPC ContentProvider & Recents task watcher Service declared in AndroidManifest.
-keep class com.modlab.sandbox.engine.sandbox.ipc.SandboxIpcProvider { *; }
-keep class com.modlab.sandbox.engine.sandbox.runtime.SandboxTaskWatcherService { *; }

# Keep kotlinx.serialization IPC & diagnostic DTOs and their generated Companion/$$serializer classes.
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keep,includedescriptorclasses class com.modlab.sandbox.engine.sandbox.ipc.** { *; }
-keep,includedescriptorclasses class com.modlab.sandbox.engine.sandbox.diagnostics.*Dto { *; }
-keep,includedescriptorclasses class com.modlab.sandbox.engine.sandbox.diagnostics.*Dto$* { *; }

# Keep Android hidden API reflection targets used by ActivityThread / LoadedApk / ContentProvider dispatchers.
-dontwarn android.app.**
-dontwarn android.content.**
-dontwarn android.os.**
-dontwarn com.android.internal.**
