package com.monitoreosc.engine

import java.nio.file.Files
import java.nio.file.StandardCopyOption

actual object NativeLoader {
    actual fun ensureLoaded(): Boolean {
        return try {
            val resource = NativeLoader::class.java.classLoader
                ?.getResourceAsStream("monitoreo_engine.dll")
                ?: return false
            val tempDir = Files.createTempDirectory("monitoreosc-native-")
            val dllFile = tempDir.resolve("monitoreo_engine.dll")
            tempDir.toFile().deleteOnExit()
            dllFile.toFile().deleteOnExit()
            resource.use { input ->
                Files.copy(input, dllFile, StandardCopyOption.REPLACE_EXISTING)
            }
            System.load(dllFile.toAbsolutePath().toString())
            true
        } catch (_: Throwable) {
            false
        }
    }
}
