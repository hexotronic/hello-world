plugins {
    id("flowpilot.android.application")
    id("flowpilot.android.compose")
    id("flowpilot.hilt")
    id("flowpilot.kotlin.serialization")
}

android {
    namespace = "app.flowpilot"

    defaultConfig {
        applicationId = "app.flowpilot"
        versionCode = 1
        versionName = "0.54.1"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            // the screensaver's settings activity is named with the package (RESEARCH §38)
            resValue("string", "flowpilot_dream_settings", "app.flowpilot.debug/app.flowpilot.blocks.android.ScreensaverSetupActivity")
            // generic credentials accounts: a type per build, so debug and release builds can be installed together
            resValue("string", "flowpilot_generic_account_type", "app.flowpilot.debug.generic")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    packaging {
        // for MediaPipe's image and text tasks only
        jniLibs.excludes += "**/libmediapipe_tasks_jni.so"
    }

    buildFeatures {
        buildConfig = true
        resValues = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

// Screenshot tests (Robolectric + Roborazzi) write PNGs to build/outputs/roborazzi.
tasks.withType<Test>().configureEach {
    systemProperty("roborazzi.test.record", "true")
    systemProperty("flowpilot.examples", rootProject.file("docs/examples").absolutePath)
}

dependencies {
    implementation(project(":model"))
    implementation(project(":expression"))
    implementation(project(":engine"))
    implementation(project(":blocks"))
    // on-device language model of the assistant (RESEARCH §56)
    implementation(libs.litertlm.android)
    // voices computed on the phone (RESEARCH §64)
    implementation(libs.mediapipe.audio) {
        // Google's usage statistics; speech doesn't need them, and nothing should leave the phone
        exclude(group = "com.google.android.datatransport")
        // LiteRT-LM brings the same library (libLiteRt.so) in the variant litert-ynnpack
        exclude(group = "com.google.ai.edge.litert", module = "litert")
    }
    implementation(project(":data"))
    implementation(project(":ui-editor"))

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.junit4)
    testRuntimeOnly(libs.junit.vintage.engine)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}

// Optional local override when Maven Central rate-limits the large Robolectric native runtime jar:
// ./gradlew :app:testDebugUnitTest -Pflowpilot.nativeRuntime=1.0.19
providers.gradleProperty("flowpilot.nativeRuntime").orNull?.let { version ->
    configurations.configureEach {
        resolutionStrategy.force("org.robolectric:nativeruntime-dist-compat:$version")
    }
}
