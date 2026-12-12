package com.modlab.sandbox.engine.xposed

object XposedNativeBridge {
    private val isLoaded: Boolean by lazy {
        runCatching { System.loadLibrary("modlab_xposed") }.isSuccess
    }

    fun isAvailable(): Boolean = isLoaded && nativeIsLinked()

    private external fun nativeIsLinked(): Boolean
}
