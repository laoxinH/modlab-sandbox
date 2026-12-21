# Binder proxy framework classes and InvocationHandler implementations used with Proxy.newProxyInstance
-keep class com.modlab.sandbox.engine.binder.AbstractBinderProxy { *; }
-keep class * extends com.modlab.sandbox.engine.binder.AbstractBinderProxy { *; }
-keep class com.modlab.sandbox.engine.binder.ServiceManagerFallbackHook { *; }
-keep class com.modlab.sandbox.engine.binder.ServiceManagerFallbackHook$* { *; }
-keep class com.modlab.sandbox.engine.binder.DefaultServiceManagerHook$* { *; }
-keep class com.modlab.sandbox.engine.binder.TypeBasedArgRewriter { *; }
-keep class com.modlab.sandbox.engine.binder.BinderReflection { *; }
-keep class com.modlab.sandbox.engine.binder.loopback.BinderLoopbackDispatcher { *; }
-keep interface com.modlab.sandbox.engine.binder.loopback.StubMethodBridge { *; }
-keep interface com.modlab.sandbox.engine.binder.** { *; }
-keep interface com.modlab.sandbox.engine.binder.proxies.** { *; }

# Android framework hidden API classes referenced reflectively
-dontwarn android.app.**
-dontwarn android.content.**
-dontwarn android.os.**
-dontwarn android.view.**
-dontwarn android.permission.**
-dontwarn android.app.job.**
-dontwarn android.net.**
-dontwarn com.android.internal.**
