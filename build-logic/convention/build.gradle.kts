plugins {
    `kotlin-dsl`
}

dependencies {
    // All Gradle plugins are put on one classpath here so that every module uses the same versions.
    implementation(libs.android.gradle.plugin)
    implementation(libs.kotlin.gradle.plugin)
    implementation(libs.kotlin.serialization.plugin)
    implementation(libs.compose.compiler.gradle.plugin)
    implementation(libs.ksp.gradle.plugin)
    implementation(libs.hilt.gradle.plugin)
    implementation(libs.room3.gradle.plugin)
}
