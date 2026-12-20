plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
}

val buildNum = (System.getenv("BUILD_NUMBER") ?: "1").toInt()

chaquopy {
    defaultConfig {
        version = "3.11"
        buildPython("python3")
        pip {
            // extracts a playable stream URL from a YouTube link/channel — pure-Python, no compiled deps
            install("yt-dlp")
        }
    }
}

android {
    packaging {
        jniLibs {
            pickFirsts += listOf("**/libc++_shared.so")
            useLegacyPackaging = true
        }
    }

    namespace = "com.elena.kodi"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.elena.kodi"
        minSdk = 26
        targetSdk = 34
        versionCode = buildNum
        versionName = "1.0.$buildNum"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_shared", "-DCMAKE_BUILD_TYPE=Release")
                cppFlags += listOf("-O3")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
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
    implementation("com.wireguard.android:tunnel:1.0.20230706")
    implementation("org.libtorrent4j:libtorrent4j:2.1.0-39")
    implementation("org.libtorrent4j:libtorrent4j-android-arm64:2.1.0-39")
    implementation("org.libtorrent4j:libtorrent4j-android-arm:2.1.0-39")
    implementation("androidx.media3:media3-exoplayer:1.9.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.9.0")
    implementation("androidx.media3:media3-exoplayer-dash:1.9.0")
    implementation("androidx.media3:media3-common:1.9.0")
    implementation("androidx.media3:media3-datasource-okhttp:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.videolan.android:libvlc-all:3.6.5")
    // mpv (libmpv + FFmpeg, like Kodi): smooth software HEVC 10-bit with GPU output
    implementation("dev.jdtech.mpv:libmpv:0.5.1")
    // FFmpeg audio decoder (AC3 / E-AC3 / DTS / TrueHD ...)
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.9.0+1")
}
