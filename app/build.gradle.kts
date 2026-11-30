plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val buildNum = (System.getenv("BUILD_NUMBER") ?: "1").toInt()

android {
    namespace = "com.elena.kodi"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.elena.kodi"
        minSdk = 26
        targetSdk = 34
        versionCode = buildNum
        versionName = "1.0.$buildNum"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    signingConfigs {
        create("elena") {
            storeFile = rootProject.file("elena.keystore")
            storePassword = "elenakodi"
            keyAlias = "elena"
            keyPassword = "elenakodi"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("elena")
        }
        debug {
            signingConfig = signingConfigs.getByName("elena")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += "-opt-in=androidx.media3.common.util.UnstableApi"
    }
    buildFeatures { buildConfig = true }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.4.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.4.1")
    implementation("androidx.media3:media3-common:1.4.1")
    // FFmpeg audio decoder (AC3 / E-AC3 / DTS / TrueHD ...)
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.4.1+1")
}
