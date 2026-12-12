# Native JNI bridge for LSPlant / ART hooking
-keep class com.modlab.sandbox.engine.xposed.XposedNativeBridge {
    native <methods>;
}

# LSPlant reflection callback receiver (XposedChainDispatcher.kt)
-keep class com.modlab.sandbox.engine.xposed.XposedChainDispatcher$HookSlot {
    java.lang.Object onNativeCallback(java.lang.Object[]);
}

# Complete libxposed API 102 surface dynamically called by external module APKs
-keep interface io.github.libxposed.api.** { *; }
-keep class io.github.libxposed.api.** { *; }

# ModLab libxposed API 102 runtime implementations exposed across classloader boundaries
-keep class com.modlab.sandbox.engine.xposed.ModLabXposedInterface { *; }
-keep class com.modlab.sandbox.engine.xposed.ModLabXposedInterface$* { *; }
-keep class com.modlab.sandbox.engine.xposed.ModLabModuleLoadedParam { *; }
-keep class com.modlab.sandbox.engine.xposed.ModLabPackageLoadedParam { *; }
-keep class com.modlab.sandbox.engine.xposed.ModLabPackageReadyParam { *; }
-keep class com.modlab.sandbox.engine.xposed.ModLabInvokers* { *; }
-keep class com.modlab.sandbox.engine.xposed.MethodInvokerImpl { *; }
-keep class com.modlab.sandbox.engine.xposed.CtorInvokerImpl { *; }
-keep class com.modlab.sandbox.engine.xposed.XposedChainDispatcher$ManagedHookHandle { *; }
-keep class com.modlab.sandbox.engine.xposed.XposedChainDispatcher$ChainStep { *; }

-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
