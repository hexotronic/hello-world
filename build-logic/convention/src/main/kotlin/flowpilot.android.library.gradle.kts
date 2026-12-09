import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Android library modules (data, ui-editor). AGP 9 brings Kotlin support built in.
plugins {
    id("com.android.library")
}

android {
    compileSdk {
        version = release(FlowPilotSdk.COMPILE) { minorApiLevel = FlowPilotSdk.COMPILE_MINOR }
    }
    defaultConfig {
        minSdk = FlowPilotSdk.MIN
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}
