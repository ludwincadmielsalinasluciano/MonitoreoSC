import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Firma propia opcional en local.properties: firma.archivo, firma.clave, firma.alias
val localSettings = Properties().apply {
    rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}

android {
    namespace = "com.monitoreosc"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "com.monitoreosc"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "0.10.0"

        ndk {
            // Muchos teléfonos con 2 GB de RAM traen un sistema de 32 bits.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++17", "-Wall", "-Wextra")
                arguments += listOf("-DANDROID_STL=c++_shared")
            }
        }
    }

    signingConfigs {
        localSettings.getProperty("firma.archivo")?.let { path ->
            create("propia") {
                storeFile = rootProject.file(path)
                storePassword = localSettings.getProperty("firma.clave")
                keyAlias = localSettings.getProperty("firma.alias")
                keyPassword = localSettings.getProperty("firma.clave")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Sin firma propia usa la de desarrollo de esta PC: sirve para instalar a mano, no para Play.
            signingConfig = signingConfigs.findByName("propia") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        prefab = true
    }

    externalNativeBuild {
        cmake {
            path = file("../native/CMakeLists.txt")
            version = "3.31.6"
        }
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.oboe)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
}
