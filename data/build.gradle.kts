plugins {
    id("flowpilot.android.library")
    id("flowpilot.room")
}

android {
    namespace = "app.flowpilot.data"
}

dependencies {
    api(project(":model"))
    api(libs.room3.runtime)
    implementation(libs.sqlite.framework)
    implementation(libs.kotlinx.coroutines.core)
    ksp(libs.room3.compiler)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.kotlinx.coroutines.test)
}
