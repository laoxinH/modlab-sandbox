# ModLab Sandbox application R8 / ProGuard rules
# Module-specific reflection, JNI, Room, Binder, and Xposed rules live in each module's consumer-rules.pro.

# Preserve stack trace line numbers and Kotlin/annotation metadata for diagnostics and Hilt/Serialization.
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod
-renamesourcefileattribute SourceFile

# Application entry point & process router
-keep class com.modlab.sandbox.ModLabApplication { *; }
-keep class com.modlab.sandbox.ApplicationProcessRouter { *; }

# Desktop shortcut trampoline & M3 Expressive launch splash activities
-keep class com.modlab.sandbox.shortcut.SandboxShortcutLaunchActivity { *; }
-keep class com.modlab.sandbox.launch.GuestLaunchSplashActivity { *; }

# Navigation Compose Type-Safe @Serializable routes (routeClass.qualifiedName & KSerializer lookup)
-keep,includedescriptorclasses class com.modlab.sandbox.navigation.** { *; }
-keepclassmembers class com.modlab.sandbox.navigation.**$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class com.modlab.sandbox.navigation.**$$serializer {
    *;
}
