import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.1.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.21"
    id("org.jetbrains.compose") version "1.8.2"
}

// CI builds count up, like the APK (an MSI needs MAJOR.MINOR.BUILD with BUILD <= 65535).
val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
val appVersion = "1.0.$buildNumber"

// A compile check without the libraries that only Google Maven / JitPack serve (for machines
// that cannot reach them): those classes are missing, so only the remaining errors matter.
val localCheck = providers.gradleProperty("localCheck").isPresent

// Android-only parts of the app; src/main/kotlin has a desktop version of each, with the same
// classes and functions, so everything else compiles unchanged.
val androidOnly = listOf(
    "MainActivity.kt",
    "playback/PlaybackService.kt",
    "playback/AudiobookPlayerCore.kt",
    "playback/ShakeDetector.kt",
    "audio/EnhancerAudioProcessor.kt",
    "music/MusicEngine.kt",
    "music/library/DecodedFileStream.kt",
    "analysis/AudioSegmentDecoder.kt",
    "download/AudioConverter.kt",
    "download/DownloadService.kt",
    "download/DownloadStore.kt",
    "scan/LibraryScanner.kt",
    "voice/VoiceControl.kt",
    "voice/VoiceControlService.kt",
    "widget/PlayerWidget.kt",
    "analysis/Accelerator.kt",
    "Platform.kt",
).map { "io/github/hexotronic/lauscher/$it" }

// Texts of the shared screens that speak of the phone, as they read on a PC.
val desktopWording = listOf(
    "Hände frei, auch mit dem Handy in der Tasche: " to "Hände frei: ",
    "auf diesem Handy" to "auf diesem PC",
    "Auf diesem Handy" to "Auf diesem PC",
    "auf deinem Handy" to "auf deinem PC",
    "auf dem Handy" to "auf dem PC",
    "dein Handy hat" to "dein PC hat",
    "das Handy rechnet" to "der PC rechnet",
    "Dateien vom Handy" to "Dateien vom PC",
    "Tondateien vom Handy" to "Tondateien vom PC",
    "\"Vom Handy\"" to "\"Vom PC\"",
    "\"Handy-Lautsprecher\"" to "\"Lautsprecher\"",
    "Handy schütteln startet den Timer neu" to "Schütteln startet den Timer neu (nur am Handy)",
    "auf einem neuen Handy" to "auf einem neuen Gerät",
    " – auch bei ausgeschaltetem Bildschirm." to ".",
    "Beim Antippen sofort abspielen" to "Beim Anklicken sofort abspielen",
    "\"Tippen zum Weiterhören\"" to "\"Klicken zum Weiterhören\"",
)

// The few expressions of the shared screens that only make sense for Android storage URIs.
val desktopCode = listOf(
    // Library folders: "D:\Hörbücher" instead of the part after the last colon of a content URI.
    "Uri.decode(folder.uri).substringAfterLast(':')" to "io.github.hexotronic.lauscher.desktop.displayPath(folder.uri)",
)

val sharedSources = tasks.register<Sync>("sharedSources") {
    inputs.property("wording", (desktopWording + desktopCode).joinToString("\n"))
    from("../app/src/main/java") {
        exclude(androidOnly)
        filesMatching("**/ui/**") {
            filter { line -> (desktopWording + desktopCode).fold(line) { text, (phone, pc) -> text.replace(phone, pc) } }
        }
    }
    // The JNI wrappers of llama.cpp and whisper.cpp; only loading the library differs.
    from("../llm/src/main/java") { exclude("**/NativeCpu.kt") }
    from("../whisper/src/main/java") { exclude("**/NativeCpu.kt", "**/WhisperNative.kt") }
    into(layout.buildDirectory.dir("shared/kotlin"))
}

val sharedResources = tasks.register<Sync>("sharedResources") {
    from("../app/src/main/res/font") { into("font") }
    from("../licenses") { into("licenses") }
    from("icons") { into("icons") }
    into(layout.buildDirectory.dir("shared/resources"))
}

val buildConfig = tasks.register("buildConfig") {
    val out = layout.buildDirectory.dir("generated/buildconfig")
    val version = appVersion
    inputs.property("version", version)
    outputs.dir(out)
    doLast {
        val file = out.get().file("io/github/hexotronic/lauscher/BuildConfig.kt").asFile
        file.parentFile.mkdirs()
        file.writeText(
            """
            |package io.github.hexotronic.lauscher
            |
            |object BuildConfig {
            |    const val APPLICATION_ID = "io.github.hexotronic.lauscher"
            |    const val VERSION_NAME = "$version"
            |    const val VERSION_CODE = $buildNumber
            |    const val DEBUG = false
            |    const val BUILD_TYPE = "release"
            |}
            |
            """.trimMargin(),
        )
    }
}

sourceSets {
    main {
        kotlin.srcDir(sharedSources)
        kotlin.srcDir(buildConfig)
        if (localCheck) kotlin.srcDir("src/localCheck/kotlin")
        resources.srcDir(sharedResources)
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        optIn.add("kotlin.RequiresOptIn")
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    // ViewModel/viewModelScope and collectAsStateWithLifecycle, as on Android (KMP versions).
    implementation("org.jetbrains.androidx.lifecycle:lifecycle-viewmodel:2.8.4")
    implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime:2.8.4")
    implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
    // Android has org.json built in.
    implementation("org.json:json:20250517")
    implementation("org.xerial:sqlite-jdbc:3.50.3.0")
    // ListenableFuture of the (desktop) MediaController connection.
    implementation("com.google.guava:guava:33.4.8-jre")
    // Title bar in the app's colours (Windows 11 DWM attributes).
    implementation("net.java.dev.jna:jna:5.14.0")
    // Media keys of the keyboard (low-level keyboard hook).
    implementation("net.java.dev.jna:jna-platform:5.14.0")
    if (!localCheck) implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.26.5")
    testImplementation("junit:junit:4.13.2")
}

if (localCheck) {
    configurations.all {
        exclude(group = "androidx.collection")
        exclude(group = "androidx.annotation")
        exclude(group = "androidx.lifecycle")
        exclude(group = "org.jetbrains.androidx.lifecycle")
    }
}

compose.desktop {
    application {
        mainClass = "io.github.hexotronic.lauscher.desktop.MainKt"
        jvmArgs += listOf("-Xss4m", "-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8")

        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe, TargetFormat.Deb)
            packageName = "Lauscher"
            packageVersion = appVersion
            description = "Hörbuch-Player mit Klangstudio, Hintergrundmusik und KI"
            vendor = "Lauscher"
            copyright = "Lauscher – freie Software"
            // sqlite-jdbc (java.sql), CPU check (jdk.management), TLS, file dialogs … all of them,
            // so no module can be missing at runtime.
            includeAllModules = true
            // ffmpeg, ffprobe and the llama.cpp / whisper.cpp libraries (see the Windows workflow):
            // files in <dir>/windows-x64 end up next to the app and are found via
            // the "compose.application.resources.dir" property.
            appResourcesRootDir.set(layout.buildDirectory.dir("app-resources"))
            windows {
                menu = true
                menuGroup = "Lauscher"
                shortcut = true
                dirChooser = true
                // Installs into the user's profile, no administrator rights needed.
                perUserInstall = true
                upgradeUuid = "6f1c2a8e-4b7d-4f53-9a2e-1d6b8c0e5a47"
                iconFile.set(project.file("icons/lauscher.ico"))
            }
            linux {
                iconFile.set(project.file("icons/lauscher.png"))
            }
        }

        buildTypes.release.proguard {
            isEnabled.set(false)
        }
    }
}
