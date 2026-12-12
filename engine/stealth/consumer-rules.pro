# engine:stealth R8 consumer rules
# Keep SigningInfoBuilder reflection calls and @Serializable PackageSignatureCache payloads.

-keep,includedescriptorclasses class com.modlab.sandbox.engine.stealth.signature.** { *; }
-keepclassmembers class com.modlab.sandbox.engine.stealth.signature.**$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class com.modlab.sandbox.engine.stealth.signature.**$$serializer {
    *;
}
-keep class com.modlab.sandbox.core.model.PackageSignatureSnapshot { *; }

-dontwarn android.content.pm.**
