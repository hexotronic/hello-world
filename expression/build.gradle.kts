plugins {
    id("flowpilot.jvm.library")
}

dependencies {
    // Used for jsonEncode/jsonDecode and the lossless value codec (no compiler plugin needed).
    api(libs.kotlinx.serialization.json)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.junit.jupiter.params)
    testRuntimeOnly(libs.junit.platform.launcher)
}
