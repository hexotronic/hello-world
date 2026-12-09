plugins {
    id("flowpilot.jvm.library")
    id("flowpilot.kotlin.serialization")
}

dependencies {
    api(libs.kotlinx.serialization.json)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    // Example flows from docs/examples are used as round-trip fixtures.
    systemProperty("flowpilot.examples", rootProject.file("docs/examples").absolutePath)
}
