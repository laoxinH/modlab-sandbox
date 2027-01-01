# Native JNI bridge for LSPlant / ART hooking
-keep class com.modlab.sandbox.engine.xposed.XposedNativeBridge {
    native <methods>;
}

# LSPlant reflection callback receiver (XposedChainDispatcher.kt)
-keep class com.modlab.sandbox.engine.xposed.XposedChainDispatcher$HookSlot {
    java.lang.Object onNativeCallback(java.lang.Object[]);
}

# Complete libxposed API 102 & service surface dynamically called by external module APKs
-keep interface io.github.libxposed.api.** { *; }
-keep class io.github.libxposed.api.** { *; }
-keep interface io.github.libxposed.service.** { *; }
-keep class io.github.libxposed.service.** { *; }

# ModLab libxposed API 102 runtime implementations exposed across classloader boundaries
-keep class com.modlab.sandbox.engine.xposed.ModLabXposedServiceStub { *; }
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
-keep class com.modlab.sandbox.engine.xposed.ModuleRemotePreferences { *; }
-keep class com.modlab.sandbox.engine.xposed.ModuleRemotePreferences$* { *; }
-keep class com.modlab.sandbox.engine.xposed.ModuleRemoteStorage { *; }
-keep class com.modlab.sandbox.engine.xposed.ModuleApiFilterClassLoader { *; }

# Isolated legacy Xposed API 82-93 compatibility layer (loaded reflectively by legacy module APKs)
-keep class de.robv.android.xposed.** { *; }
-keep interface de.robv.android.xposed.** { *; }
-keep class android.content.res.XResources { *; }
-keep class android.content.res.XResources$* { *; }
-keep class android.content.res.XModuleResources { *; }
-keep class android.content.res.XResForwarder { *; }
-keep class android.app.AndroidAppHelper { *; }
-keep class external.org.apache.commons.lang3.** { *; }
-keep class com.modlab.sandbox.engine.xposed.LegacyXposedRuntime { *; }
-keep class com.modlab.sandbox.engine.xposed.LegacyXposedRuntime$* { *; }
-keep class com.modlab.sandbox.engine.xposed.LegacyXposedModuleLoader { *; }
-keep class com.modlab.sandbox.engine.xposed.LegacyXposedModuleLoader$* { *; }

-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
