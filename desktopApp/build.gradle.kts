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

compose.desktop {
    application {
        mainClass = "com.monitoreosc.desktop.MainKt"
        jvmArgs += listOf("--enable-native-access=ALL-UNNAMED")

        nativeDistributions {
            targetFormats(TargetFormat.Exe, TargetFormat.Msi)
            packageName = "MonitoreoSC"
            packageVersion = "0.1.0"
            description = "Monitoreo personal in-ear de baja latencia — Evaluacion Fase 0"
            vendor = "MonitoreoSC"
            modules("java.instrument", "java.management", "jdk.management", "jdk.unsupported")

            windows {
                menuGroup = "MonitoreoSC"
                shortcut = true
                dirChooser = true
                upgradeUuid = "9f18c7d4-2b43-49b0-a1d5-8c0e6f3a4102"
            }
        }
    }
}
