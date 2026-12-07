import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val media3 = "1.11.1"

android {
    namespace = "com.hexotronic.fluxplayer"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "com.hexotronic.fluxplayer"
        minSdk = 26
        targetSdk = 36
        versionCode = 35
        versionName = "3.5.0"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    signingConfigs {
        create("release") {
            val ks = System.getenv("FLUX_KEYSTORE")
            if (ks != null && file(ks).exists()) {
                storeFile = file(ks)
                storePassword = System.getenv("FLUX_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("FLUX_KEY_ALIAS")
                keyPassword = System.getenv("FLUX_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            val release = signingConfigs.getByName("release")
            signingConfig = if (release.storeFile != null) release else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    packaging {
        jniLibs {
            // komprimiert: libVLC/FFmpeg für alle Architekturen wären unkomprimiert ~140 MB Download; so wird beim
            // Installieren nur die passende Architektur entpackt
            useLegacyPackaging = true
            // VLC-Engine nur für Handys/Tablets (ARM); x86_64 (Emulator/Chromebook) spart ~60 MB
            excludes += listOf("lib/x86_64/libvlc.so", "lib/x86_64/libvlcjni.so", "lib/x86_64/libc++_shared.so")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")

    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    implementation("androidx.media3:media3-exoplayer-smoothstreaming:$media3")
    implementation("androidx.media3:media3-exoplayer-rtsp:$media3")
    implementation("androidx.media3:media3-datasource-rtmp:$media3")
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    // FFmpeg-Decoder (AC3, E-AC3, DTS, TrueHD, Software-Video-Decoder ...)
    implementation("io.github.anilbeesetti:nextlib-media3ext:$media3-0.19.0")
    // Ausweich-Engine für Formate, die Android/FFmpeg-Erweiterung nicht dekodieren (WMV/VC-1, DivX, RealVideo, ProRes …), LGPL 2.1
    implementation("org.videolan.android:libvlc-all:3.7.7") {
        // zieht sonst legacy-support-v4 mit Fragment 1.0.0 (Lint-Fehler im Release); libVLC selbst nutzt nur
        // annotation, core, collection und lifecycle – die bringt die App in neueren Versionen mit
        exclude(group = "androidx.legacy")
    }

    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    // NAS über SMB2/3 (UGREEN & Co.); Krypto (MD4, AES-CMAC/CCM) liefert FluxPlayer selbst -> ohne BouncyCastle
    implementation("com.hierynomus:smbj:0.15.0") {
        exclude(group = "org.bouncycastle")
    }

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation(platform("androidx.compose:compose-bom:2026.11.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
