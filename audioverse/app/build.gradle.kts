plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.jaygordonai.audioverse.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.jaygordonai.audioverse"
        minSdk = 29
        targetSdk = 35
        versionCode = 47
        versionName = "0.23.3-alpha"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Media Capture bundles Python + yt-dlp + FFmpeg per CPU type: phones (arm64), older Onn / Google TV boxes (armv7), emulator (x86_64).
    }

    signingConfigs {
        getByName("debug") {
            // Stable debug key from the DEBUG_KEYSTORE_BASE64 GitHub secret (written by CI).
            // Without it, each CI build gets a new debug key and you must uninstall before reinstalling.
            val ks = rootProject.file("keystore/debug.keystore")
            if (ks.exists()) {
                storeFile = ks
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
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
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    // youtubedl-android unpacks its Python/FFmpeg from native-library zips, so they must be extracted at install.
    packaging { jniLibs { useLegacyPackaging = true; pickFirsts += "**/libc++_shared.so" } }
    // One APK per CPU type keeps the phone download small (arm64 = Galaxy phones; armeabi-v7a = older Onn boxes; x86_64 = emulator).
    splits { abi { isEnable = true; reset(); include("arm64-v8a", "armeabi-v7a", "x86_64"); isUniversalApk = false } }
}

dependencies {
    implementation(libs.androidx.annotation.experimental)
    implementation(project(":core:dsp"))
    implementation(project(":core:network"))
    implementation(project(":core:playback"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.extractor)
    implementation(libs.media3.session)
    implementation(libs.media3.transformer)
    implementation(libs.media3.ui)
    implementation(libs.kotlinx.coroutines.android)
    // Media Capture: yt-dlp + Python + FFmpeg for Android (github.com/yausername/youtubedl-android, Maven Central)
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    // Antenna TV (Tablo direct): libVLC plays 1080i MPEG-2 + Dolby AC-3 on phones without those decoders (LGPL-2.1).
    implementation("org.videolan.android:libvlc-all:3.6.5")

    testImplementation(libs.junit)
    // Real org.json and an XML pull parser for unit tests (android.jar only has stubs).
    testImplementation("org.json:json:20240303")
    testImplementation("net.sf.kxml:kxml2:2.3.0")
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
