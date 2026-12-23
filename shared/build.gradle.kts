import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val hasAndroidSdk = gradle.extra["monitoreo.hasAndroidSdk"] as Boolean
if (hasAndroidSdk) {
    apply(plugin = "com.android.kotlin.multiplatform.library")
}

val nativeOutDir = layout.buildDirectory.dir("generated/nativeResources/windows-x64")

val buildWindowsNative = tasks.register<Exec>("buildWindowsNative") {
    group = "build"
    description = "Compila monitoreo_engine.dll (C++17 + WASAPI + ASIO + Opus) para Windows x64"
    val scriptFile = rootProject.file("tools/build_windows_native.ps1")
    for (dir in listOf("core", "net", "server", "client", "platform", "jni")) {
        inputs.dir(rootProject.file("native/$dir"))
    }
    inputs.file(scriptFile)
    inputs.file(rootProject.file("native/MonitorEngine.h"))
    inputs.file(rootProject.file("native/MonitorEngine.cpp"))
    inputs.file(rootProject.file("native/CMakeLists.txt"))
    outputs.dir(nativeOutDir)

    onlyIf { System.getProperty("os.name").lowercase().contains("win") }

    commandLine(
        "powershell", "-NoProfile", "-ExecutionPolicy", "Bypass",
        "-File", scriptFile.absolutePath,
        "-OutResourceDir", nativeOutDir.get().asFile.absolutePath
    )
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }
    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
    if (hasAndroidSdk) {
        targets.withType<KotlinMultiplatformAndroidLibraryTarget>().configureEach {
            namespace = "com.monitoreosc.shared"
            compileSdk {
                version = release(37) {
                    minorApiLevel = 2
                }
            }
            minSdk = 26
            compilerOptions {
                jvmTarget.set(JvmTarget.JVM_17)
            }
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.jb.compose.runtime)
            implementation(libs.jb.compose.foundation)
            implementation(libs.jb.compose.material3)
            implementation(libs.jb.compose.ui)

            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
        named("desktopMain") {
            resources.srcDir(nativeOutDir)
            dependencies {
                implementation(libs.jb.compose.desktop.windows.x64)
                implementation(libs.kotlinx.coroutines.swing)
                implementation(libs.zxing.core)
            }
        }
        named("desktopTest") {
            dependencies {
                implementation(libs.junit)
            }
        }
    }
}

tasks.matching { it.name == "desktopProcessResources" }.configureEach {
    dependsOn(buildWindowsNative)
}

tasks.withType<Test>().configureEach {
    // Una JVM por clase: así ninguna prueba esconde que otra ya cargó la biblioteca nativa.
    setForkEvery(1)
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
