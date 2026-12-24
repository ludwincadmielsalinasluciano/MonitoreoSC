import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

kotlin {
    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    sourceSets {
        named("desktopMain") {
            dependencies {
                implementation(project(":shared"))
                implementation(libs.jb.compose.desktop.windows.x64)
                implementation(libs.jb.compose.ui)
                implementation(libs.jb.compose.foundation)
                implementation(libs.jb.compose.material3)
                implementation(libs.kotlinx.coroutines.swing)
            }
        }
    }
}

// La app de Android viaja dentro del programa: los músicos la bajan de la PC con el código QR.
val embeddedResources = layout.buildDirectory.dir("recursos")
val copyAndroidApp = tasks.register<Copy>("copyAndroidApp") {
    if (gradle.extra["monitoreo.hasAndroidSdk"] as Boolean) {
        dependsOn(":app:assembleRelease")
        from(rootProject.file("app/build/outputs/apk/release")) {
            include("*.apk")
            rename { "MonitoreoSC.apk" }
        }
    }
    into(embeddedResources.map { it.dir("common") })
}
tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(copyAndroidApp) }

compose.desktop {
    application {
        mainClass = "com.monitoreosc.desktop.MainKt"
        jvmArgs += listOf("--enable-native-access=ALL-UNNAMED")

        nativeDistributions {
            targetFormats(TargetFormat.Exe, TargetFormat.Msi)
            packageName = "MonitoreoSC"
            packageVersion = "0.10.0"
            description = "Monitoreo personal in-ear de baja latencia"
            vendor = "MonitoreoSC"
            appResourcesRootDir.set(embeddedResources)
            modules("java.instrument", "java.management", "java.prefs", "jdk.httpserver", "jdk.management", "jdk.unsupported")

            windows {
                iconFile.set(project.file("icono/MonitoreoSC.ico"))
                menuGroup = "MonitoreoSC"
                shortcut = true
                dirChooser = true
                upgradeUuid = "9f18c7d4-2b43-49b0-a1d5-8c0e6f3a4102"
            }
        }
    }
}
