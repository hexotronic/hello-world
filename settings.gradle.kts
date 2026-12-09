pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "FlowPilot"

// Pure Kotlin/JVM modules
include(":model")
include(":expression")
include(":engine")

// Android modules (the Android block package "blocks" follows in Phase 5)
include(":data")
include(":ui-editor")
include(":app")
