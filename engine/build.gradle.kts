plugins {
    id("flowpilot.jvm.library")
}

dependencies {
    api(project(":model"))
    api(project(":expression"))
    api(libs.kotlinx.coroutines.core)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
    systemProperty("flowpilot.examples", rootProject.file("docs/examples").absolutePath)
}
