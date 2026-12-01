package com.hexotronic.fluxplayer.lan

import android.view.KeyEvent
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Handy wird gesteuert: Eingabe-Ereignisse -> Aktionen der Bedienungshilfe (Gesten, Zurück/Home, Text).
 * Reine Logik (testbar); ausgeführt von [FluxAccessibilityService].
 */
class GesturePlanner {
    sealed class Action {
        /** Fingerbewegung über die Punkte (Pixel), Dauer in ms (1 Punkt = Tippen/langes Drücken). */
        data class Gesture(val points: List<Pair<Float, Float>>, val durationMs: Long) : Action()
        /** back, home, recents, notifications */
        data class Global(val action: String) : Action()
        data class Text(val s: String) : Action()
        /** Bearbeitung im Textfeld: Backspace, Delete, ArrowLeft, ArrowRight, Home, End, Enter, ctrl+a/c/v/x */
        data class Edit(val key: String) : Action()
        /** true = lauter, false = leiser, null = stumm umschalten */
        data class Volume(val up: Boolean?) : Action()
    }

    var width = 1080
    var height = 2400
    private var lastX = 0.5
    private var lastY = 0.5
    private var downAt = -1L
    private val path = ArrayList<Pair<Float, Float>>()
    private var ctrl = false

    private fun px(x: Double) = (x.coerceIn(0.0, 1.0) * (width - 1)).toFloat()
    private fun py(y: Double) = (y.coerceIn(0.0, 1.0) * (height - 1)).toFloat()

    private fun addPoint(x: Double, y: Double) {
        val p = px(x) to py(y)
        val last = path.lastOrNull()
        if (last == null || hypot(p.first - last.first, p.second - last.second) >= 2f) path += p
        if (path.size > 200) path.removeAt(path.size / 2) // Gesten-Pfade kurz halten
    }

    fun handle(ev: RemoteEvent, nowMs: Long): List<Action> {
        when (ev) {
            is RemoteEvent.Move -> {
                lastX = ev.x
                lastY = ev.y
                if (downAt >= 0) addPoint(ev.x, ev.y)
            }
            is RemoteEvent.Rel -> {
                lastX = (lastX + ev.dx).coerceIn(0.0, 1.0)
                lastY = (lastY + ev.dy).coerceIn(0.0, 1.0)
                if (downAt >= 0) addPoint(lastX, lastY)
            }
            is RemoteEvent.Button -> {
                if (ev.x != null && ev.y != null) {
                    lastX = ev.x
                    lastY = ev.y
                }
                if (ev.b == 2) return if (ev.down) listOf(Action.Global("back")) else emptyList() // Rechtsklick = Zurück
                if (ev.b == 1) return if (ev.down) listOf(Action.Global("home")) else emptyList()
                if (ev.down) {
                    downAt = nowMs
                    path.clear()
                    path += px(lastX) to py(lastY)
                    return emptyList()
                }
                if (downAt < 0) return emptyList()
                addPoint(lastX, lastY)
                val dur = (nowMs - downAt).coerceIn(1, 10_000)
                downAt = -1
                val first = path.first()
                val moved = path.maxOf { hypot(it.first - first.first, it.second - first.second) }
                val pts = ArrayList(path)
                path.clear()
                return if (moved < 12f) {
                    // Tippen (kurz) oder langes Drücken (ab ~0,45 s)
                    listOf(Action.Gesture(listOf(first), if (dur >= 450) maxOf(dur, 600) else minOf(dur, 80)))
                } else listOf(Action.Gesture(pts, dur.coerceIn(50, 10_000)))
            }
            is RemoteEvent.Wheel -> {
                // Mausrad = Wischen: Rad nach unten -> Inhalt nach unten -> Finger nach oben
                val x = px(ev.x ?: lastX)
                val y = py(ev.y ?: lastY)
                val dy = (-ev.dy * 0.12 * height).coerceIn(-0.45 * height, 0.45 * height).toFloat()
                val dx = (-ev.dx * 0.12 * width).coerceIn(-0.45 * width, 0.45 * width).toFloat()
                val sx = (x).coerceIn(0.05f * width - minOf(0f, dx), 0.95f * width - maxOf(0f, dx))
                val sy = (y).coerceIn(0.05f * height - minOf(0f, dy), 0.95f * height - maxOf(0f, dy))
                return listOf(Action.Gesture(listOf(sx to sy, (sx + dx) to (sy + dy)), 180))
            }
            is RemoteEvent.Key -> {
                if (ev.key == "Control") {
                    ctrl = ev.down
                    return emptyList()
                }
                if (!ev.down) return emptyList()
                return when (ev.key) {
                    "Escape" -> listOf(Action.Global("back"))
                    "Meta" -> listOf(Action.Global("home"))
                    "Enter", "Backspace", "Delete", "ArrowLeft", "ArrowRight", "Home", "End" -> listOf(Action.Edit(ev.key))
                    "AudioVolumeUp" -> listOf(Action.Volume(true))
                    "AudioVolumeDown" -> listOf(Action.Volume(false))
                    "AudioVolumeMute" -> listOf(Action.Volume(null))
                    " " -> listOf(Action.Text(" "))
                    else -> when {
                        ctrl && ev.key in setOf("a", "c", "v", "x") -> listOf(Action.Edit("ctrl+" + ev.key))
                        !ctrl && ev.key.codePointCount(0, ev.key.length) == 1 -> listOf(Action.Text(ev.key))
                        else -> emptyList()
                    }
                }
            }
            is RemoteEvent.Text -> return listOf(Action.Text(ev.s))
            is RemoteEvent.Nav -> return listOf(Action.Global(ev.a))
        }
        return emptyList()
    }
}

/** Reine Textbearbeitung für Eingabefelder (Bedienungshilfe kann nur den ganzen Text setzen). */
object TextEdit {
    data class Result(val text: String, val cursor: Int)

    private fun prev(s: String, i: Int) = if (i <= 0) 0 else s.offsetByCodePoints(i, -1)
    private fun next(s: String, i: Int) = if (i >= s.length) s.length else s.offsetByCodePoints(i, 1)

    /** [start]/[end] = Auswahl (gleich = Cursor; -1 = unbekannt -> Ende). null = nichts zu tun. */
    fun apply(text: String, start: Int, end: Int, key: String?, insert: String? = null): Result? {
        val len = text.length
        var a = if (start < 0) len else start.coerceIn(0, len)
        var b = if (end < 0) a else end.coerceIn(0, len)
        if (a > b) a = b.also { b = a }
        if (insert != null) return Result(text.substring(0, a) + insert + text.substring(b), a + insert.length)
        return when (key) {
            "Backspace" -> if (a != b) Result(text.removeRange(a, b), a) else if (a == 0) null else prev(text, a).let { Result(text.removeRange(it, a), it) }
            "Delete" -> if (a != b) Result(text.removeRange(a, b), a) else if (a >= len) null else Result(text.removeRange(a, next(text, a)), a)
            "ArrowLeft" -> Result(text, if (a != b) a else prev(text, a))
            "ArrowRight" -> Result(text, if (a != b) b else next(text, b))
            "Home" -> Result(text, 0)
            "End" -> Result(text, len)
            else -> null
        }
    }
}

/**
 * Handy steuert ein anderes Gerät: Touch -> Maus.
 * Direkt: Tippen = Klick an der Stelle, Ziehen = Ziehen mit gedrückter Taste, lange drücken = Rechtsklick.
 * Touchpad: Finger bewegt den Mauszeiger relativ, Tippen = Klick am Zeiger.
 * In beiden Modi: zwei Finger schieben = Mausrad, zwei Finger tippen = Rechtsklick,
 * zwei Finger auseinander/zusammen = Zoomen der Ansicht (nur hier am Handy, nichts wird gesendet; [zooming]).
 * Koordinaten in Pixeln der Ansicht (viewW × viewH); slop/notch in Pixeln.
 */
class TouchMapper(var viewW: Float, var viewH: Float, private val slop: Float = 24f, private val notch: Float = 60f) {
    enum class Mode { DIRECT, TOUCHPAD }

    var mode = Mode.DIRECT
    var sensitivity = 1.6

    private enum class State { IDLE, PENDING, DRAG, LONG, TWO, ZOOM }

    /** Läuft gerade eine Zoom-Geste (Abstand der Finger hat sich deutlich geändert)? Bleibt bis zum Loslassen. */
    val zooming: Boolean get() = state == State.ZOOM

    private var state = State.IDLE
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var startT = 0L
    private var twoStartT = 0L
    private var twoMoved = false
    private var twoLastX = 0f
    private var twoLastY = 0f
    private var twoStartSpread = 0f
    private var wheelX = 0f
    private var wheelY = 0f
    private var lastTapT = -10_000L
    private var padDrag = false

    private fun nx(x: Float) = (x.toDouble() / viewW).coerceIn(0.0, 1.0)
    private fun ny(y: Float) = (y.toDouble() / viewH).coerceIn(0.0, 1.0)

    /** Erster Finger. */
    fun down(x: Float, y: Float, t: Long): List<RemoteEvent> {
        state = State.PENDING
        startX = x; startY = y; lastX = x; lastY = y; startT = t
        if (mode == Mode.TOUCHPAD && t - lastTapT < 300) {
            // Doppeltippen und halten = Ziehen
            padDrag = true
            return listOf(RemoteEvent.Button(true, 0))
        }
        return emptyList()
    }

    /** Weitere Finger: Zwei-Finger-Geste (Mausrad / Rechtsklick / Zoom). [spread] = Abstand der Finger. */
    fun secondDown(cx: Float, cy: Float, t: Long, spread: Float = 0f): List<RemoteEvent> {
        val out = ArrayList<RemoteEvent>()
        if (state == State.DRAG && mode == Mode.DIRECT) out += RemoteEvent.Button(false, 0, nx(lastX), ny(lastY))
        if (padDrag) { out += RemoteEvent.Button(false, 0); padDrag = false }
        state = State.TWO
        twoStartT = t
        twoMoved = false
        twoLastX = cx; twoLastY = cy
        twoStartSpread = spread
        wheelX = 0f; wheelY = 0f
        return out
    }

    /** Bewegung; bei zwei Fingern ist (x, y) der Mittelpunkt und [spread] der Fingerabstand. */
    fun move(x: Float, y: Float, t: Long, spread: Float = 0f): List<RemoteEvent> {
        when (state) {
            State.PENDING -> {
                if (hypot(x - startX, y - startY) < slop) return emptyList()
                state = State.DRAG
                if (mode == Mode.DIRECT) {
                    lastX = x; lastY = y
                    return listOf(RemoteEvent.Move(nx(startX), ny(startY)), RemoteEvent.Button(true, 0, nx(startX), ny(startY)), RemoteEvent.Move(nx(x), ny(y)))
                }
                return rel(x, y)
            }
            State.DRAG -> {
                if (mode == Mode.DIRECT) {
                    lastX = x; lastY = y
                    return listOf(RemoteEvent.Move(nx(x), ny(y)))
                }
                return rel(x, y)
            }
            State.TWO -> {
                // Finger gehen auseinander/zusammen, bevor gescrollt wurde -> Zoom (lokal)
                if (!twoMoved && twoStartSpread > 0f && spread > 0f && abs(spread / twoStartSpread - 1f) > ZOOM_START) {
                    state = State.ZOOM
                    return emptyList()
                }
                wheelX += x - twoLastX
                wheelY += y - twoLastY
                twoLastX = x; twoLastY = y
                if (abs(wheelX) < notch / 4 && abs(wheelY) < notch / 4) return emptyList()
                twoMoved = true
                // natürliches Scrollen: Finger nach oben -> Inhalt nach unten
                val ev = RemoteEvent.Wheel((-wheelX / notch).toDouble(), (-wheelY / notch).toDouble())
                wheelX = 0f; wheelY = 0f
                return listOf(ev)
            }
            else -> return emptyList()
        }
    }

    companion object {
        /** Relative Abstandsänderung, ab der zwei Finger als Zoom statt Mausrad gelten. */
        const val ZOOM_START = 0.10f
    }

    private fun rel(x: Float, y: Float): List<RemoteEvent> {
        val dx = (x - lastX).toDouble() / viewW * sensitivity
        val dy = (y - lastY).toDouble() / viewH * sensitivity
        lastX = x; lastY = y
        return if (dx == 0.0 && dy == 0.0) emptyList() else listOf(RemoteEvent.Rel(dx, dy))
    }

    /** Regelmäßig aufrufen (langes Drücken erkennen). */
    fun tick(t: Long): List<RemoteEvent> {
        if (state != State.PENDING || padDrag || t - startT < 550) return emptyList()
        state = State.LONG
        return if (mode == Mode.DIRECT) rightClick(nx(startX), ny(startY)) else rightClick(null, null)
    }

    private fun rightClick(x: Double?, y: Double?): List<RemoteEvent> {
        val out = ArrayList<RemoteEvent>()
        if (x != null && y != null) out += RemoteEvent.Move(x, y)
        out += RemoteEvent.Button(true, 2, x, y)
        out += RemoteEvent.Button(false, 2, x, y)
        return out
    }

    /** Letzter Finger hoch. */
    fun up(x: Float, y: Float, t: Long): List<RemoteEvent> {
        val s = state
        state = State.IDLE
        if (padDrag) {
            padDrag = false
            return listOf(RemoteEvent.Button(false, 0))
        }
        return when (s) {
            State.PENDING -> {
                lastTapT = t
                if (mode == Mode.DIRECT) {
                    val px = nx(startX)
                    val py = ny(startY)
                    listOf(RemoteEvent.Move(px, py), RemoteEvent.Button(true, 0, px, py), RemoteEvent.Button(false, 0, px, py))
                } else listOf(RemoteEvent.Button(true, 0), RemoteEvent.Button(false, 0))
            }
            State.DRAG -> if (mode == Mode.DIRECT) listOf(RemoteEvent.Button(false, 0, nx(x), ny(y))) else emptyList()
            State.TWO -> if (!twoMoved && t - twoStartT < 350) rightClick(if (mode == Mode.DIRECT) nx(twoLastX) else null, if (mode == Mode.DIRECT) ny(twoLastY) else null) else emptyList()
            else -> emptyList()
        }
    }

    fun cancel(): List<RemoteEvent> {
        val out = if (state == State.DRAG && mode == Mode.DIRECT || padDrag) listOf(RemoteEvent.Button(false, 0)) else emptyList()
        state = State.IDLE
        padDrag = false
        return out
    }
}

/** Externe (oder Bildschirm-)Tastatur am Handy -> Ereignisse für das gesteuerte Gerät. */
object KeyMapper {
    private val NAMES = mapOf(
        KeyEvent.KEYCODE_ENTER to "Enter", KeyEvent.KEYCODE_NUMPAD_ENTER to "Enter", KeyEvent.KEYCODE_DEL to "Backspace",
        KeyEvent.KEYCODE_FORWARD_DEL to "Delete", KeyEvent.KEYCODE_TAB to "Tab", KeyEvent.KEYCODE_ESCAPE to "Escape",
        KeyEvent.KEYCODE_DPAD_UP to "ArrowUp", KeyEvent.KEYCODE_DPAD_DOWN to "ArrowDown", KeyEvent.KEYCODE_DPAD_LEFT to "ArrowLeft",
        KeyEvent.KEYCODE_DPAD_RIGHT to "ArrowRight", KeyEvent.KEYCODE_MOVE_HOME to "Home", KeyEvent.KEYCODE_MOVE_END to "End",
        KeyEvent.KEYCODE_PAGE_UP to "PageUp", KeyEvent.KEYCODE_PAGE_DOWN to "PageDown", KeyEvent.KEYCODE_INSERT to "Insert",
        KeyEvent.KEYCODE_CTRL_LEFT to "Control", KeyEvent.KEYCODE_CTRL_RIGHT to "Control", KeyEvent.KEYCODE_SHIFT_LEFT to "Shift",
        KeyEvent.KEYCODE_SHIFT_RIGHT to "Shift", KeyEvent.KEYCODE_ALT_LEFT to "Alt", KeyEvent.KEYCODE_ALT_RIGHT to "AltGraph",
        KeyEvent.KEYCODE_META_LEFT to "Meta", KeyEvent.KEYCODE_META_RIGHT to "Meta", KeyEvent.KEYCODE_CAPS_LOCK to "CapsLock",
        KeyEvent.KEYCODE_SYSRQ to "PrintScreen", KeyEvent.KEYCODE_BREAK to "Pause", KeyEvent.KEYCODE_NUM_LOCK to "NumLock",
        KeyEvent.KEYCODE_SCROLL_LOCK to "ScrollLock", KeyEvent.KEYCODE_MENU to "ContextMenu",
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE to "MediaPlayPause", KeyEvent.KEYCODE_MEDIA_NEXT to "MediaTrackNext",
        KeyEvent.KEYCODE_MEDIA_PREVIOUS to "MediaTrackPrevious", KeyEvent.KEYCODE_VOLUME_MUTE to "AudioVolumeMute"
    ) + (1..12).associate { (KeyEvent.KEYCODE_F1 + it - 1) to "F$it" }

    /**
     * [unicode] = erzeugtes Zeichen (KeyEvent.getUnicodeChar(metaState), 0 = keins).
     * Druckbare Zeichen ohne Strg/Win gehen als Text (Layout des Handys, AltGr inklusive), alles andere als Taste.
     */
    fun map(keyCode: Int, down: Boolean, unicode: Int, ctrl: Boolean, meta: Boolean): List<RemoteEvent> {
        val printable = unicode > 0 && !Character.isISOControl(unicode)
        if (printable && !ctrl && !meta) return if (down) listOf(RemoteEvent.Text(String(Character.toChars(unicode)))) else emptyList()
        val name = NAMES[keyCode] ?: when (keyCode) {
            in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> ('a' + (keyCode - KeyEvent.KEYCODE_A)).toString()
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> ('0' + (keyCode - KeyEvent.KEYCODE_0)).toString()
            KeyEvent.KEYCODE_SPACE -> " "
            else -> if (printable) String(Character.toChars(unicode)).lowercase() else return emptyList()
        }
        return listOf(RemoteEvent.Key(name, down))
    }
}
