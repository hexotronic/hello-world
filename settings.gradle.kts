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

// Phase 2: pure Kotlin/JVM modules. Android modules (blocks, data, ui-editor, app) follow in Phase 3.
include(":model")
include(":expression")
include(":engine")
