package com.monitoreosc.engine

actual object NativeLoader {
    actual fun ensureLoaded(): Boolean {
        return try {
            System.loadLibrary("monitoreo_engine")
            true
        } catch (_: Throwable) {
            false
        }
    }
}
