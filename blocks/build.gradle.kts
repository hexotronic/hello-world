plugins {
    id("flowpilot.android.library")
}

android {
    namespace = "app.flowpilot.blocks"
}

dependencies {
    api(project(":engine"))
    api(project(":expression"))
    api(project(":model"))

    implementation(libs.androidx.core.ktx)
    // pins the version core-ktx asks for (1.0.0) to the one the app resolves anyway
    implementation(libs.androidx.collection)
    implementation(libs.kotlinx.coroutines.android)
    // privileged service through Shizuku (E26) and access to hidden Bluetooth methods
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.hiddenapibypass)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.kotlinx.coroutines.test)
    // the TLS library Android has built in, for the wireless debugging tests
    testImplementation(libs.conscrypt)
}
