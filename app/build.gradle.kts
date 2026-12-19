plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.plumafiles.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.plumafiles.app"
        // Android 11+ : desde ahí existe el permiso "Acceso a todos los archivos".
        minSdk = 30
        targetSdk = 35
        versionCode = 100
        versionName = "1.1.4"

        // Solo arm64 (el Motorola de Kevin y casi todo teléfono actual).
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        jniLibs {
            // El .so de Rust y el de JNA se cargan desde la APK sin extraer.
            useLegacyPackaging = false
        }
    }
}

dependencies {
    // JNA es el puente que usa el código Kotlin generado por UniFFI.
    implementation("net.java.dev.jna:jna:5.19.1@aar")
    // Reproductor interno (v0.2.0): solo el núcleo de ExoPlayer,
    // sin dash/hls/rtsp ni decodificadores por software. Los
    // controles son propios (PlayerActivity), sin media3-ui.
    implementation("androidx.media3:media3-exoplayer:1.8.0")
}
