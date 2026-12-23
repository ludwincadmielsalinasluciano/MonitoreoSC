import java.util.Properties

pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_PROJECT)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "MonitoreoSC"

include(":shared")
include(":desktopApp")

val localPropsFile = file("local.properties")
val localProps = Properties().apply {
    if (localPropsFile.isFile) localPropsFile.inputStream().use { load(it) }
}
val sdkDirPath = localProps.getProperty("sdk.dir")
    ?: System.getenv("ANDROID_HOME")
    ?: System.getenv("ANDROID_SDK_ROOT")
val hasAndroidSdk = !sdkDirPath.isNullOrBlank() && file(sdkDirPath).isDirectory

if (hasAndroidSdk) {
    include(":app")
} else {
    println("[MonitoreoSC] Android SDK no detectado -> Modo Windows Desktop activo (:shared, :desktopApp).")
}
