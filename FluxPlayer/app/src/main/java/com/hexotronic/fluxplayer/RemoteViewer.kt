package com.hexotronic.fluxplayer

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.hexotronic.fluxplayer.lan.InputSender
import com.hexotronic.fluxplayer.lan.KeyMapper
import com.hexotronic.fluxplayer.lan.RemoteEvent
import com.hexotronic.fluxplayer.lan.TouchMapper
import kotlin.math.hypot

/**
 * Fernsteuer-Modus der Live-Ansicht: Touch als Maus (Direkt/Touchpad), Bildschirm- und externe Tastatur,
 * angeschlossene Maus, Sondertasten und – bei Android-Zielen – Zurück/Home/Apps.
 */
@SuppressLint("ClickableViewAccessibility", "SetTextI18n")
class RemoteViewer(
    private val context: Context,
    private val root: FrameLayout,
    private val video: View,
    buttons: LinearLayout,
    inputUrl: String,
    platform: String
) {
    private val dp = context.resources.displayMetrics.density
    val sender = InputSender(inputUrl)
    private val mapper = TouchMapper(1f, 1f, slop = 10 * dp, notch = 40 * dp)
    private val handler = Handler(Looper.getMainLooper())
    private var ctrlSticky = false
    private var altSticky = false
    private lateinit var ctrlBtn: Button
    private lateinit var altBtn: Button
    private val keyRow: HorizontalScrollView
    private val catcher: KeyCatcher
    private val ticker = object : Runnable {
        override fun run() {
            send(mapper.tick(SystemClock.uptimeMillis()))
            handler.postDelayed(this, 100)
        }
    }
    val sentEvents: Int get() = sender.sent
    /** Zwei-Finger-Zoom der Ansicht: (Faktor, Mittelpunkt x/y, Verschiebung x/y) in Pixeln der Ansicht. */
    var onZoom: ((Float, Float, Float, Float, Float) -> Unit)? = null
    /** Erste Berührung des Bilds (z. B. Leiste sofort ausblenden). */
    var onTouchImage: (() -> Unit)? = null
    private var lastSpread = 0f
    private var lastCx = 0f
    private var lastCy = 0f

    init {
        val modeBtn = button("Direkt") { b ->
            mapper.mode = if (mapper.mode == TouchMapper.Mode.DIRECT) TouchMapper.Mode.TOUCHPAD else TouchMapper.Mode.DIRECT
            b.text = if (mapper.mode == TouchMapper.Mode.DIRECT) "Direkt" else "Touchpad"
        }
        val extra = mutableListOf(modeBtn, button("⌨ Tastatur") { toggleKeyboard() })
        if (platform == "android") {
            extra += button("◀") { send(listOf(RemoteEvent.Nav("back"))) }
            extra += button("●") { send(listOf(RemoteEvent.Nav("home"))) }
            extra += button("▢") { send(listOf(RemoteEvent.Nav("recents"))) }
        }
        extra.forEachIndexed { i, b -> buttons.addView(b, i) }

        // Sondertasten über der Tastatur
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xEE16161A.toInt())
            setPadding(0, (4 * dp).toInt(), (6 * dp).toInt(), (4 * dp).toInt())
        }
        fun key(label: String, name: String) = row.addView(button(label) { tap(name) })
        key("Esc", "Escape")
        key("Tab", "Tab")
        ctrlBtn = button("Strg") { ctrlSticky = !ctrlSticky; updateSticky() }.also { row.addView(it) }
        altBtn = button("Alt") { altSticky = !altSticky; updateSticky() }.also { row.addView(it) }
        key("Win", "Meta")
        key("←", "ArrowLeft"); key("↑", "ArrowUp"); key("↓", "ArrowDown"); key("→", "ArrowRight")
        key("Entf", "Delete"); key("Pos1", "Home"); key("Ende", "End"); key("Bild↑", "PageUp"); key("Bild↓", "PageDown")
        for (i in 1..12) key("F$i", "F$i")
        keyRow = HorizontalScrollView(context).apply { addView(row); visibility = View.GONE }
        root.addView(keyRow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        // Sondertasten über der eingeblendeten Tastatur halten
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            (keyRow.layoutParams as FrameLayout.LayoutParams).bottomMargin = ime
            keyRow.requestLayout()
            if (ime == 0 && keyRow.visibility == View.VISIBLE && !catcherWantsKeyboard) keyRow.visibility = View.GONE
            insets
        }
        catcher = KeyCatcher(context) { send(it) }
        root.addView(catcher, FrameLayout.LayoutParams(1, 1))
        root.setOnTouchListener { _, e -> onTouch(e); true }
        handler.post(ticker)
    }

    private var catcherWantsKeyboard = false

    private fun button(label: String, onClick: (Button) -> Unit): Button = barButton(context, label, onClick)

    private fun updateSticky() {
        ctrlBtn.setTextColor(if (ctrlSticky) 0xFFFF7A3D.toInt() else Color.WHITE)
        altBtn.setTextColor(if (altSticky) 0xFFFF7A3D.toInt() else Color.WHITE)
    }

    private fun tap(name: String) = send(listOf(RemoteEvent.Key(name, true), RemoteEvent.Key(name, false)))

    private fun toggleKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (keyRow.visibility == View.VISIBLE) {
            catcherWantsKeyboard = false
            keyRow.visibility = View.GONE
            imm.hideSoftInputFromWindow(catcher.windowToken, 0)
        } else {
            catcherWantsKeyboard = true
            keyRow.visibility = View.VISIBLE
            catcher.requestFocus()
            imm.showSoftInput(catcher, InputMethodManager.SHOW_IMPLICIT)
            handler.postDelayed({ catcherWantsKeyboard = false }, 1500)
        }
    }

    /** Einmal-Modifikatoren (Strg/Alt aus der Sondertasten-Leiste) um die nächste Eingabe legen. */
    private fun withSticky(evs: List<RemoteEvent>): List<RemoteEvent> {
        if (!ctrlSticky && !altSticky) return evs
        val trigger = evs.any { it is RemoteEvent.Text || (it is RemoteEvent.Key && it.down && it.key != "Control" && it.key != "Alt") }
        if (!trigger) return evs
        val mods = listOfNotNull(if (ctrlSticky) "Control" else null, if (altSticky) "Alt" else null)
        val out = ArrayList<RemoteEvent>()
        mods.forEach { out += RemoteEvent.Key(it, true) }
        for (e in evs) {
            if (e is RemoteEvent.Text) {
                for (cp in e.s.codePoints().toArray()) {
                    val k = String(Character.toChars(cp)).lowercase()
                    out += RemoteEvent.Key(k, true)
                    out += RemoteEvent.Key(k, false)
                }
            } else out += e
        }
        mods.reversed().forEach { out += RemoteEvent.Key(it, false) }
        ctrlSticky = false
        altSticky = false
        updateSticky()
        return out
    }

    fun send(evs: List<RemoteEvent>) {
        if (evs.isNotEmpty()) sender.send(withSticky(evs))
    }

    private fun onTouch(e: MotionEvent) {
        if (e.isFromSource(InputDevice.SOURCE_MOUSE)) {
            mouse(e)
            return
        }
        mapper.viewW = video.width.coerceAtLeast(1).toFloat()
        mapper.viewH = video.height.coerceAtLeast(1).toFloat()
        val t = SystemClock.uptimeMillis()
        fun x(i: Int) = e.getX(i) - video.left
        fun y(i: Int) = e.getY(i) - video.top
        fun cx() = (0 until e.pointerCount).map { x(it) }.average().toFloat()
        fun cy() = (0 until e.pointerCount).map { y(it) }.average().toFloat()
        // Mittelpunkt (in Pixeln der Ansicht) und Abstand der ersten beiden Finger, ohne einen gerade gehobenen Finger
        fun pinch(skip: Int = -1): Triple<Float, Float, Float> {
            val ids = (0 until e.pointerCount).filter { it != skip }.take(2)
            if (ids.size < 2) return Triple(e.getX(ids.firstOrNull() ?: 0), e.getY(ids.firstOrNull() ?: 0), 0f)
            val (a, b) = ids
            return Triple((e.getX(a) + e.getX(b)) / 2, (e.getY(a) + e.getY(b)) / 2, hypot(e.getX(a) - e.getX(b), e.getY(a) - e.getY(b)))
        }
        fun remember(p: Triple<Float, Float, Float>) { lastCx = p.first; lastCy = p.second; lastSpread = p.third }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { onTouchImage?.invoke(); send(mapper.down(x(0), y(0), t)) }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val p = pinch()
                remember(p)
                if (e.pointerCount == 2) send(mapper.secondDown(cx(), cy(), t, p.third))
            }
            MotionEvent.ACTION_POINTER_UP -> remember(pinch(e.actionIndex))
            MotionEvent.ACTION_MOVE -> {
                if (e.pointerCount >= 2) {
                    val p = pinch()
                    send(mapper.move(cx(), cy(), t, p.third))
                    if (mapper.zooming && lastSpread > 0f && p.third > 0f) {
                        onZoom?.invoke(p.third / lastSpread, p.first, p.second, p.first - lastCx, p.second - lastCy)
                    }
                    remember(p)
                } else if (!mapper.zooming) {
                    send(mapper.move(x(0), y(0), t))
                }
            }
            MotionEvent.ACTION_UP -> send(mapper.up(x(0), y(0), t))
            MotionEvent.ACTION_CANCEL -> send(mapper.cancel())
        }
    }

    private fun pos(e: MotionEvent): Pair<Double, Double> {
        val w = video.width.coerceAtLeast(1)
        val h = video.height.coerceAtLeast(1)
        return ((e.x - video.left) / w).toDouble().coerceIn(0.0, 1.0) to ((e.y - video.top) / h).toDouble().coerceIn(0.0, 1.0)
    }

    /** Angeschlossene Maus (USB/Bluetooth) am Handy: direkt durchreichen. */
    private fun mouse(e: MotionEvent) {
        val (x, y) = pos(e)
        val b = when (e.actionButton) { MotionEvent.BUTTON_SECONDARY -> 2; MotionEvent.BUTTON_TERTIARY -> 1; else -> 0 }
        when (e.actionMasked) {
            MotionEvent.ACTION_BUTTON_PRESS -> send(listOf(RemoteEvent.Button(true, b, x, y)))
            MotionEvent.ACTION_BUTTON_RELEASE -> send(listOf(RemoteEvent.Button(false, b, x, y)))
            MotionEvent.ACTION_MOVE -> send(listOf(RemoteEvent.Move(x, y)))
        }
    }

    /** Aus Activity.onGenericMotionEvent: Maus bewegen (ohne Taste) und Mausrad. */
    fun onGeneric(e: MotionEvent): Boolean {
        if (!e.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) return false
        val (x, y) = pos(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_MOVE -> send(listOf(RemoteEvent.Move(x, y)))
            MotionEvent.ACTION_SCROLL -> {
                val v = -e.getAxisValue(MotionEvent.AXIS_VSCROLL).toDouble()
                val h = e.getAxisValue(MotionEvent.AXIS_HSCROLL).toDouble()
                if (v != 0.0 || h != 0.0) send(listOf(RemoteEvent.Wheel(h, v, x, y)))
            }
            else -> return false
        }
        return true
    }

    /** Aus Activity.dispatchKeyEvent: Tasten der externen Tastatur (Zurück/Lautstärke bleiben beim Handy). */
    fun onKey(e: KeyEvent): Boolean {
        when (e.keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_HOME,
            KeyEvent.KEYCODE_APP_SWITCH, KeyEvent.KEYCODE_POWER -> return false
        }
        if (e.action != KeyEvent.ACTION_DOWN && e.action != KeyEvent.ACTION_UP) return false
        val evs = KeyMapper.map(e.keyCode, e.action == KeyEvent.ACTION_DOWN, e.getUnicodeChar(e.metaState), e.isCtrlPressed, e.isMetaPressed)
        if (evs.isEmpty()) return false
        send(evs)
        return true
    }

    fun close() {
        handler.removeCallbacks(ticker)
        send(mapper.cancel())
        if (ctrlSticky || altSticky) {
            ctrlSticky = false
            altSticky = false
        }
        sender.close()
    }

    /**
     * Unsichtbare Ansicht, die die Bildschirmtastatur annimmt: Zeichen als Text, Löschen als Backspace.
     * Ohne Wortvorschläge (sonst schicken manche Tastaturen ganze Wörter verspätet).
     */
    private class KeyCatcher(context: Context, private val out: (List<RemoteEvent>) -> Unit) : View(context) {
        init {
            isFocusable = true
            isFocusableInTouchMode = true
        }

        override fun onCheckIsTextEditor() = true

        override fun onCreateInputConnection(info: EditorInfo): InputConnection {
            info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            info.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NONE
            return object : BaseInputConnection(this, false) {
                private var composing = ""

                private fun diff(old: String, new: String) {
                    var p = 0
                    while (p < old.length && p < new.length && old[p] == new[p]) p++
                    val evs = ArrayList<RemoteEvent>()
                    repeat(old.codePointCount(p, old.length)) { evs += RemoteEvent.Key("Backspace", true); evs += RemoteEvent.Key("Backspace", false) }
                    if (p < new.length) evs += RemoteEvent.Text(new.substring(p))
                    out(evs)
                }

                override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                    diff(composing, text.toString())
                    composing = ""
                    return true
                }

                override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
                    diff(composing, text.toString())
                    composing = text.toString()
                    return true
                }

                override fun finishComposingText(): Boolean {
                    composing = ""
                    return true
                }

                override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                    val evs = ArrayList<RemoteEvent>()
                    repeat(beforeLength.coerceAtMost(50)) { evs += RemoteEvent.Key("Backspace", true); evs += RemoteEvent.Key("Backspace", false) }
                    repeat(afterLength.coerceAtMost(50)) { evs += RemoteEvent.Key("Delete", true); evs += RemoteEvent.Key("Delete", false) }
                    out(evs)
                    return true
                }

                override fun performEditorAction(actionCode: Int): Boolean {
                    out(listOf(RemoteEvent.Key("Enter", true), RemoteEvent.Key("Enter", false)))
                    return true
                }

                override fun sendKeyEvent(event: KeyEvent): Boolean {
                    val evs = KeyMapper.map(event.keyCode, event.action == KeyEvent.ACTION_DOWN, event.getUnicodeChar(event.metaState), event.isCtrlPressed, event.isMetaPressed)
                    out(evs)
                    return true
                }
            }
        }
    }
}

/** Kompakter Knopf für die Leisten der Live-Ansicht (weiß auf halbtransparent, ohne Großbuchstaben). */
fun barButton(context: Context, label: String, onClick: (Button) -> Unit): Button {
    val dp = context.resources.displayMetrics.density
    return Button(context).apply {
        text = label
        isAllCaps = false
        textSize = 13f
        setTextColor(Color.WHITE)
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        stateListAnimator = null
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x40FFFFFF),
            android.graphics.drawable.GradientDrawable().apply { setColor(0x33FFFFFF); cornerRadius = 8 * dp; setStroke((1 * dp).toInt().coerceAtLeast(1), 0x22FFFFFF) },
            null
        )
        setPadding((12 * dp).toInt(), (7 * dp).toInt(), (12 * dp).toInt(), (7 * dp).toInt())
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = (6 * dp).toInt() }
        setOnClickListener { onClick(this) }
    }
}
