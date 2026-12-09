import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The app module.
plugins {
    id("com.android.application")
}

android {
    compileSdk {
        version = release(FlowPilotSdk.COMPILE) { minorApiLevel = FlowPilotSdk.COMPILE_MINOR }
    }
    defaultConfig {
        minSdk = FlowPilotSdk.MIN
        targetSdk = FlowPilotSdk.TARGET
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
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
