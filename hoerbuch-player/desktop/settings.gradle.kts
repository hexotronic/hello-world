// Lauscher for Windows (and other desktops): a Compose Desktop app that compiles the Android app's
// sources (../app/src/main/java) together with desktop versions of the Android-only parts.
// Built on its own: ../gradlew -p desktop packageMsi (Windows) or run (any desktop).
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

val localCheck = providers.gradleProperty("localCheck").isPresent

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        // Compose Desktop needs a few androidx libraries (collection, annotation, lifecycle).
        if (!localCheck) google()
        // NewPipe Extractor (search and audio streams of YouTube, PeerTube, SoundCloud, Bandcamp,
        // media.ccc.de) is only published there.
        if (!localCheck) {
            maven("https://jitpack.io") {
                content { includeGroup("com.github.TeamNewPipe") }
            }
        }
    }
}

rootProject.name = "Lauscher"
