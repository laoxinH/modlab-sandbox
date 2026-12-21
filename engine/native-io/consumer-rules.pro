# engine:native-io R8 consumer rules
# Keep JNI entry points on NativeIoBridge and ProcStealthConfig configuration models.

-keep,includedescriptorclasses class com.modlab.sandbox.engine.nativeio.NativeIoBridge {
    native <methods>;
}
-keep,includedescriptorclasses class com.modlab.sandbox.engine.nativeio.NativeCrashRecorderBridge {
    native <methods>;
}
-keep,includedescriptorclasses class com.modlab.sandbox.engine.nativeio.BinderTransactHookBridge {
    native <methods>;
}
-keep class com.modlab.sandbox.engine.nativeio.ProcStealthConfig { *; }
-keep class com.modlab.sandbox.engine.nativeio.ProcStealthConfig$* { *; }
