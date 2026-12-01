package com.hexotronic.fluxplayer

/**
 * Zoom und Verschieben der Live-Ansicht (Spiegeln/Fernsteuern) – nur lokal, das Bild des anderen Geräts bleibt gleich.
 * Rechnet in Pixeln der Ansicht: [left]/[top] = linke obere Ecke der gezoomten Bildfläche, [width]/[height] = ihre Größe.
 * Ist das Bild größer als die Ansicht, bleibt es randlos (kein Verschieben über den Rand), sonst mittig.
 */
class ViewZoom(val maxZoom: Float = 5f) {
    var zoom = 1f
        private set
    var left = 0f
        private set
    var top = 0f
        private set
    private var viewW = 0f
    private var viewH = 0f
    private var baseW = 0f
    private var baseH = 0f

    val width: Float get() = baseW * zoom
    val height: Float get() = baseH * zoom
    val zoomed: Boolean get() = zoom > 1.001f

    /** Ansicht und eingepasste Bildgröße bei Zoom 1 (z. B. nach Drehen oder neuer Videogröße). */
    fun setBase(viewW: Float, viewH: Float, baseW: Float, baseH: Float) {
        // gleicher Bildpunkt bleibt in der Mitte (Mitte der bisherigen Ansicht)
        val fx = if (width > 0f) (this.viewW / 2f - left) / width else 0.5f
        val fy = if (height > 0f) (this.viewH / 2f - top) / height else 0.5f
        this.viewW = viewW; this.viewH = viewH; this.baseW = baseW; this.baseH = baseH
        left = viewW / 2f - fx * width
        top = viewH / 2f - fy * height
        if (!zoomed) { left = (viewW - width) / 2f; top = (viewH - height) / 2f }
        clamp()
    }

    /** Um den Faktor [f] zoomen; der Bildpunkt unter (fx, fy) bleibt an seiner Stelle. */
    fun scaleBy(f: Float, fx: Float, fy: Float) {
        if (!f.isFinite() || f <= 0f) return
        var nz = (zoom * f).coerceIn(1f, maxZoom)
        if (nz < 1.03f) nz = 1f // einrasten
        val k = nz / zoom
        left = fx - (fx - left) * k
        top = fy - (fy - top) * k
        zoom = nz
        clamp()
    }

    fun panBy(dx: Float, dy: Float) {
        left += dx
        top += dy
        clamp()
    }

    fun reset() {
        zoom = 1f
        clamp()
    }

    /** Punkt der Ansicht -> Anteil im Bild (0..1), z. B. für Mausposition. */
    fun toImage(x: Float, y: Float): Pair<Double, Double> =
        ((x - left) / width.coerceAtLeast(1f)).toDouble().coerceIn(0.0, 1.0) to ((y - top) / height.coerceAtLeast(1f)).toDouble().coerceIn(0.0, 1.0)

    private fun clamp() {
        val w = width
        val h = height
        left = if (w <= viewW) (viewW - w) / 2f else left.coerceIn(viewW - w, 0f)
        top = if (h <= viewH) (viewH - h) / 2f else top.coerceIn(viewH - h, 0f)
    }
}
