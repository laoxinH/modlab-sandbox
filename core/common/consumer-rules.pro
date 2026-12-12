# core:common R8 consumer rules
# Keep AndroidHiddenApiBypass and ModLab reflection helpers intact under R8 minification.

-keep class org.lsposed.hiddenapibypass.** { *; }
-keep class com.modlab.sandbox.core.common.HiddenApiBridge { *; }
-keep class com.modlab.sandbox.core.common.reflection.** { *; }

-dontwarn dalvik.system.**
-dontwarn sun.misc.Unsafe
