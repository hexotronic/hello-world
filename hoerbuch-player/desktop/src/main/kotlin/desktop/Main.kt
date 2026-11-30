package io.github.hexotronic.lauscher.desktop

import android.content.DesktopPreferences
import android.net.Uri
import android.util.Log
import androidx.activity.compose.BackDispatcher
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.isTraySupported
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.graphics.luminance
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.hexotronic.lauscher.LauscherApp
import io.github.hexotronic.lauscher.playback.PlaybackHub
import io.github.hexotronic.lauscher.playback.PlaybackService
import io.github.hexotronic.lauscher.ui.LauscherRoot
import io.github.hexotronic.lauscher.ui.MainViewModel
import io.github.hexotronic.lauscher.ui.Screen
import io.github.hexotronic.lauscher.ui.theme.LauscherTheme
import java.awt.Dimension
import java.io.File
import javax.imageio.ImageIO
import javax.swing.UIManager
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.system.exitProcess

/** Command line: audio files to open, and the options of the Android app's test extras. */
class Options(args: Array<String>) {
    val files = ArrayList<File>()
    var demo = false
    var screen: String? = null
    var importPath: String? = null
    var bookTextPath: String? = null
    var analyze = false
    var selfTest: File? = null

    init {
        var i = 0
        while (i < args.size) {
            val a = args[i]
            fun value(): String? = args.getOrNull(++i)
            when (a) {
                "--demo" -> demo = true
                "--screen" -> screen = value()
                "--import" -> importPath = value()
                "--book-text" -> bookTextPath = value()
                "--analyze" -> analyze = true
                "--selftest" -> selfTest = File(value() ?: "selftest")
                else -> if (!a.startsWith("--")) File(a).takeIf { it.exists() }?.let(files::add)
            }
            i++
        }
    }
}

private fun icon(): Painter? = runCatching {
    Thread.currentThread().contextClassLoader.getResourceAsStream("icons/lauscher.png")?.use { ImageIO.read(it) }?.toPainter()
}.getOrNull()

fun main(args: Array<String>) {
    val options = Options(args)
    runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
    Thread.setDefaultUncaughtExceptionHandler { t, e -> Log.e("Lauscher", "Unerwarteter Fehler in ${t.name}", e) }

    val app = LauscherApp()
    app.onCreate()
    Log.i("Lauscher", "Lauscher ${io.github.hexotronic.lauscher.BuildConfig.VERSION_NAME} startet, Daten in ${DesktopPaths.home}")

    options.selfTest?.let { dir ->
        val ok = SelfTest.run(app, dir)
        DesktopPreferences.flush()
        exitProcess(if (ok) 0 else 1)
    }

    application {
        val vm = remember { MainViewModel(app) }
        val windowState = remember {
            val saved = WindowStyle.saved()
            WindowState(
                placement = if (saved?.maximized == true) WindowPlacement.Maximized else WindowPlacement.Floating,
                position = saved?.takeIf { it.x >= 0 && it.y >= 0 }?.let { WindowPosition(it.x.dp, it.y.dp) } ?: WindowPosition.PlatformDefault,
                size = DpSize((saved?.width ?: 1240).dp, (saved?.height ?: 820).dp),
            )
        }
        val frame = remember { java.util.concurrent.atomic.AtomicReference<java.awt.Frame?>(null) }
        val icon = remember { icon() }
        val np by DesktopIntegration.nowPlaying.collectAsState()
        val title = np.book?.let { "${it.title} – Lauscher" } ?: "Lauscher"

        fun quit() {
            frame.get()?.let { WindowStyle.save(it) }
            shutdown(app)
            exitApplication()
        }

        if (isTraySupported && icon != null) {
            Tray(
                icon = icon,
                tooltip = np.book?.let { (if (np.isPlaying) "▶ " else "❚❚ ") + it.title } ?: "Lauscher",
                onAction = { windowState.isMinimized = false },
                menu = {
                    Item(if (np.playWhenReady) "Pause" else "Wiedergabe", onClick = { vm.togglePlayPause() })
                    Item("Zurück", onClick = { PlaybackHub.core.value?.rewind() })
                    Item("Vor", onClick = { PlaybackHub.core.value?.forward() })
                    Item("Nächstes Kapitel", onClick = { PlaybackHub.core.value?.nextChapter() })
                    Separator()
                    Item("Lauscher beenden", onClick = { quit() })
                },
            )
        }

        Window(
            onCloseRequest = { quit() },
            title = title,
            icon = icon,
            state = windowState,
            onKeyEvent = { handleKey(it, vm) },
        ) {
            LaunchedEffect(Unit) {
                window.minimumSize = Dimension(420, 560)
                frame.set(window)
                FileDialogs.window = window
                startup(app, vm, options)
            }
            val settings by vm.settings.collectAsStateWithLifecycle()
            LauscherTheme(settings.theme, settings.dynamicColor) {
                // The Windows title bar in the colours of the design.
                val colors = androidx.compose.material3.MaterialTheme.colorScheme
                val ink = io.github.hexotronic.lauscher.ui.theme.LocalRetro.current.ink
                LaunchedEffect(colors.surfaceContainer, colors.onSurface, ink) {
                    val dark = colors.surface.luminance() < 0.4f
                    WindowStyle.apply(window, colors.surfaceContainer, colors.onSurface, ink, dark)
                }
                LauscherRoot(vm)
            }
        }
    }
}

/** What MainActivity does in onCreate/onStart on Android. */
private fun startup(app: LauscherApp, vm: MainViewModel, options: Options) {
    vm.connect()
    if (!Ffmpeg.available) vm.toast("FFmpeg fehlt – Wiedergabe und Analyse gehen nicht. Bitte Lauscher neu installieren.")
    if (options.demo) vm.createDemo(play = true)
    options.importPath?.let { vm.importLocalFile(it, options.analyze) }
    options.bookTextPath?.let { vm.importBookTextFile(it, options.analyze) }
    if (options.files.isNotEmpty()) vm.addFiles(options.files.map(Uri::fromFile), play = true)
    options.screen?.let(vm::openScreen)
    if (vm.settings.value.autoRescan) vm.rescan(quiet = true)
    app.downloads.resumeInterrupted()
    app.voice.appVisible = true
    app.voice.ensureRunning()
    // Media keys of the keyboard, also while another window is in front – only with a book loaded,
    // so Lauscher does not start playing when they are meant for another player.
    MediaKeys.install(wanted = { PlaybackHub.core.value?.state?.value?.book != null }) { key ->
        javax.swing.SwingUtilities.invokeLater {
            val core = PlaybackHub.core.value
            when (key) {
                MediaKeys.Key.PLAY_PAUSE -> vm.togglePlayPause()
                MediaKeys.Key.NEXT -> core?.onNextButton()
                MediaKeys.Key.PREVIOUS -> core?.onPreviousButton()
                MediaKeys.Key.STOP -> core?.pause()
            }
        }
    }
    // Which graphics card the AI can use (loads the AI libraries in the background).
    Thread({ io.github.hexotronic.lauscher.analysis.Accelerator.probe() }, "LauscherGpuCheck").apply {
        isDaemon = true
        start()
    }
    // Analyses other devices put into the cloud file (Google Drive folder) since the last time.
    app.appScope.launch { app.cloud.syncIfDue() }
}

/**
 * Keys the screens did not use. Space and the arrow keys control playback only on the player
 * screen and never while text is being typed (Compose hands a typed space to the window as
 * well); the media keys and Escape (back) work everywhere.
 */
private fun handleKey(event: KeyEvent, vm: MainViewModel): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    val core = PlaybackHub.core.value
    val typing = (event.nativeKeyEvent as? java.awt.event.KeyEvent)?.component?.inputMethodRequests != null
    val onPlayer = vm.current == Screen.Player && !vm.chatOpen.value && !typing
    return when (event.key) {
        Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> if (MediaKeys.installed) false else {
            vm.togglePlayPause()
            true
        }
        Key.MediaNext -> if (MediaKeys.installed) false else core?.onNextButton()?.let { true } ?: false
        Key.MediaPrevious -> if (MediaKeys.installed) false else core?.onPreviousButton()?.let { true } ?: false
        Key.Spacebar -> if (onPlayer) {
            vm.togglePlayPause()
            true
        } else {
            false
        }
        Key.DirectionLeft -> if (onPlayer) core?.rewind()?.let { true } ?: false else false
        Key.DirectionRight -> if (onPlayer) core?.forward()?.let { true } ?: false else false
        Key.PageDown -> if (onPlayer) core?.onNextButton()?.let { true } ?: false else false
        Key.PageUp -> if (onPlayer) core?.onPreviousButton()?.let { true } ?: false else false
        Key.Escape, Key.Back -> !typing && BackDispatcher.dispatch()
        else -> false
    }
}

/** Saves the position and settings before the app ends. */
fun shutdown(app: LauscherApp) {
    runCatching { app.analysis.stop() }
    runCatching { PlaybackService.stop() }
    // What was analysed here goes to the cloud file; the Google Drive folder is a local disk, so this is quick.
    runCatching { runBlocking { withTimeoutOrNull(15_000) { app.cloud.syncIfDue(minIntervalMs = 2 * 60_000L) } } }
    DesktopPreferences.flush()
}
