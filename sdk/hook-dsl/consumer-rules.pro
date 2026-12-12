# sdk:hook-dsl R8 consumer rules
# Preserve public libxposed API 102 Kotlin DSL surface for external/dynamic module consumers.

-keep class com.modlab.sandbox.sdk.hookdsl.** { *; }
-dontwarn io.github.libxposed.api.**
