// Hilt dependency injection with KSP.
plugins {
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

// Hilt 2.61 (latest) ships kotlin-metadata-jvm 2.3.x, which cannot read Kotlin 2.5 class metadata.
// Align it with the Kotlin compiler version until a Dagger release does so itself.
val kotlinVersion = extensions.getByType<VersionCatalogsExtension>().named("libs")
    .findVersion("kotlin").get().requiredVersion

configurations.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.jetbrains.kotlin" && requested.name == "kotlin-metadata-jvm") {
            useVersion(kotlinVersion)
            because("Hilt must read Kotlin $kotlinVersion metadata")
        }
    }
}
