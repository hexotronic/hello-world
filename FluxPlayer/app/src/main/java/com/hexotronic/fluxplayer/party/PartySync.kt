package com.hexotronic.fluxplayer.party

import com.hexotronic.fluxplayer.party.PartyProtocol as P

/**
 * Abgleich eines Gastes mit dem Gastgeber (wie desktop/src/renderer/party.js): Der Player folgt der Uhr des Gastgebers –
 * große Abweichung → springen (so weit voraus, wie ein Sprung dauert), kleine → Tempo unhörbar anpassen. Bedienung durch
 * den Gast selbst wird erkannt (alles, was nicht vom Abgleich kommt) und als Aktion an den Gastgeber gegeben.
 */
class PartySync(private val p: Playback) {
    /** Sicht auf den Player (Sekunden) */
    interface Playback {
        val position: Double
        /** NaN = unbekannt */
        val duration: Double
        /** soll laufen (play/pause), auch während des Puffers */
        val playWhenReady: Boolean
        val buffering: Boolean
        val ended: Boolean
        /** Video geladen (Dauer/erste Bilder da) */
        val loaded: Boolean
        val rate: Double
        fun play()
        fun pause()
        fun seek(sec: Double)
        fun setRate(rate: Double)
    }

    /** Aktion des Gastes für den Gastgeber */
    data class UserAct(val type: String, val pos: Double? = null, val rate: Double? = null)

    var state: P.State? = null
    var offsetMs = 0.0
    var ready = false
        private set
    private var ticks = 0
    /** bis dahin kein Abgleich (eigene Aktion unterwegs) */
    var holdUntil = 0L
    private var selfSeek: Double? = null
    private var selfRate: Double? = null
    private var seekAt = 0L
    private var nextSeek = 0L
    var seekLatency = 0.4
        private set

    fun reset() {
        ready = false; ticks = 0; holdUntil = 0; selfSeek = null; selfRate = null; seekAt = 0; nextSeek = 0; seekLatency = 0.4
    }

    fun expected(now: Long): Double {
        var e = P.predict(state, now + offsetMs.toLong())
        val d = p.duration
        if (d.isFinite() && d > 0) e = minOf(e, maxOf(0.0, d - 0.05))
        return e
    }

    /** Gast ohne Steuerrecht: Abgleich stellt sofort den Stand des Gastgebers wieder her */
    fun revert() {
        holdUntil = 0
    }

    /** regelmäßig aufrufen (ca. alle 250–400 ms) */
    fun tick(now: Long) {
        val st = state ?: return
        if (!p.loaded || now < holdUntil) return
        val expected = expected(now)
        if (st.playing && !p.playWhenReady && !p.ended) p.play()
        if (!st.playing && p.playWhenReady) p.pause()
        if (!p.buffering) {
            val adv = P.syncAdvice(expected, p.position, st.playing, st.rate)
            if (adv.seek != null && now >= nextSeek) {
                val d = p.duration
                val target = if (st.playing) minOf(adv.seek + seekLatency * st.rate, if (d.isFinite() && d > 0) d - 0.05 else Double.MAX_VALUE) else adv.seek
                selfSeek = target
                seekAt = now
                nextSeek = now + 2500
                p.seek(target)
            }
            val rate = if (adv.seek != null) st.rate else adv.rate
            if (Math.abs(p.rate - rate) > 0.0005) {
                selfRate = rate
                p.setRate(rate)
            }
        }
        if (++ticks >= 3 && !p.buffering) ready = true
    }

    /** Sprung ohne Rückmeldung (z. B. schon gepuffert): nach 5 s nicht mehr als Messung werten */
    fun expireSeek(now: Long) {
        if (seekAt != 0L && now - seekAt > 5000) seekAt = 0
    }

    /** Player wieder bereit nach einem Sprung: Dauer eines Sprungs lernen */
    fun onReady(now: Long) {
        if (seekAt == 0L) return
        val took = (now - seekAt) / 1000.0
        seekAt = 0
        seekLatency = (seekLatency * 0.5 + took * 0.5).coerceIn(0.1, 5.0)
        nextSeek = now + 1500
    }

    /** Gast hat abgespielt/pausiert */
    fun onPlayWhenReady(playing: Boolean): UserAct? {
        val st = state ?: return null
        if (!ready) return null
        return when {
            playing && !st.playing -> UserAct("play", pos = p.position)
            !playing && st.playing && !p.ended -> UserAct("pause", pos = p.position)
            else -> null
        }
    }

    /** Sprung im Player (Ziel [to] in s) */
    fun onSeek(to: Double, now: Long): UserAct? {
        val s = selfSeek
        if (s != null && Math.abs(to - s) < 0.35) {
            selfSeek = null
            return null
        }
        if (!ready || state == null) return null
        if (Math.abs(to - expected(now)) < 1.0) return null // kleine Sprünge regelt der Abgleich
        return UserAct("seek", pos = to)
    }

    /** Tempo im Player geändert */
    fun onRate(rate: Double): UserAct? {
        val st = state ?: return null
        val s = selfRate
        if (s != null && Math.abs(rate - s) < 0.0005) return null
        if (!ready || Math.abs(rate - st.rate) < 0.0005) return null
        return UserAct("rate", rate = rate)
    }
}
