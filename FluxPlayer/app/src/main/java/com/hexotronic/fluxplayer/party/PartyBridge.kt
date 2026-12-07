package com.hexotronic.fluxplayer.party

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import com.hexotronic.fluxplayer.data.MediaSubtitle
import org.json.JSONObject

/**
 * Verbindet den Player mit der Runde („Gemeinsam schauen“), wie desktop/src/renderer/party.js:
 * Gastgeber meldet seinen Stand und führt Befehle der Gäste aus; Gast folgt dem Gastgeber ([PartySync]) und gibt
 * eigene Bedienung als Aktion weiter (ohne Steuerrecht: zurück zum Stand des Gastgebers).
 */
class PartyBridge(
    private val player: Player,
    private val host: Host,
) : Player.Listener {
    /** was der Player-Bildschirm dafür bereitstellt */
    interface Host {
        /** Tempo setzen, ohne es als Vorliebe zu speichern */
        fun partyRate(rate: Float)
        fun partyFeedback(text: String, ms: Long = 1500)
        /** Gast: neues Video der Runde laden */
        fun partyReload()
        /** Gast: Runde vorbei */
        fun partyEnded(reason: String)
    }

    private val now: () -> Long = System::currentTimeMillis

    private val sync = PartySync(object : PartySync.Playback {
        override val position get() = player.currentPosition / 1000.0
        override val duration get() = player.duration.let { if (it == C.TIME_UNSET || it <= 0) Double.NaN else it / 1000.0 }
        override val playWhenReady get() = player.playWhenReady
        override val buffering get() = player.playbackState == Player.STATE_BUFFERING
        override val ended get() = player.playbackState == Player.STATE_ENDED
        override val loaded get() = player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING ||
            player.playbackState == Player.STATE_ENDED
        override val rate get() = player.playbackParameters.speed.toDouble()
        override fun play() {
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            player.play()
        }
        override fun pause() = player.pause()
        override fun seek(sec: Double) = player.seekTo((sec * 1000).toLong().coerceAtLeast(0))
        override fun setRate(rate: Double) = host.partyRate(rate.toFloat())
    })

    private var statusAt = 0L
    private var clockAt = 0L
    private var hostReportAt = 0L
    private var buffering = false
    private var hostBuf = false
    /** Gast ohne Steuerrecht hat für einen Anruf o. Ä. angehalten: nicht sofort wieder starten */
    private var suspended = false
    private var pendingSeek: Runnable? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    fun attach() {
        player.addListener(this)
        Party.onCommand = { c -> onCommand(c) }
        Party.onGuestMedia = { sync.reset(); host.partyReload() }
        Party.onGuestEnd = { reason -> sync.reset(); host.partyEnded(reason) }
    }

    fun detach() {
        player.removeListener(this)
        pendingSeek?.let { main.removeCallbacks(it) }
        if (Party.onCommand != null) Party.onCommand = null
        Party.onGuestMedia = null
        Party.onGuestEnd = null
    }

    /** App im Vordergrund/Hintergrund: Gast hält im Hintergrund nur bei sich an (nicht für alle) */
    fun foreground(on: Boolean) {
        if (!Party.isGuest) return
        suspended = !on
    }

        /** Gast: neues Video geladen (Abgleich beginnt von vorn) */
    fun guestLoaded() {
        sync.reset()
        suspended = false
        buffering = false
        statusAt = 0
    }

    private val isGuestMedia: Boolean
        get() = Party.isGuest && player.currentMediaItem?.mediaId?.let { it == Party.guestUrl } == true

    private val isHostMedia: Boolean
        get() = Party.isHost && player.currentMediaItem?.mediaId?.let { it == Party.hostSrc } == true

    private fun hostPlaying() = player.playWhenReady && player.playbackState != Player.STATE_ENDED

    private fun hostReport(force: Boolean) {
        if (!isHostMedia) return
        hostReportAt = now()
        Party.hostUpdate(hostPlaying(), player.currentPosition / 1000.0, player.playbackParameters.speed.toDouble(), force)
    }

    /** alle 250 ms vom Player-Bildschirm */
    fun tick() {
        val t = now()
        if (Party.isHost) {
            if (t - hostReportAt > 2000 && hostPlaying()) hostReport(false)
            return
        }
        if (!isGuestMedia) return
        if (t - clockAt > 30_000) { clockAt = t; Party.refreshClock() }
        if (t - statusAt > 10_000) sendStatus()
        sync.state = Party.state
        sync.offsetMs = Party.offsetMs
        sync.expireSeek(t)
        if (suspended) return
        sync.tick(t)
    }

    private fun sendStatus() {
        statusAt = now()
        Party.act("status", JSONObject().put("buffering", buffering).put("pos", player.currentPosition / 1000.0))
    }

    // ------------------------------------------------------------------ Gastgeber: Befehle der Gäste

    private fun onCommand(c: PartyHost.Command) {
        if (!isHostMedia) return
        val posMs = (c.pos * 1000).toLong()
        when (c.type) {
            "seek" -> player.seekTo(posMs)
            "play" -> {
                if (Math.abs(player.currentPosition - posMs) > 600) player.seekTo(posMs)
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(posMs)
                player.play()
            }
            "pause" -> {
                player.pause()
                if (Math.abs(player.currentPosition - posMs) > 600) player.seekTo(posMs)
            }
            "rate" -> if (c.rate > 0) host.partyRate(c.rate.toFloat())
        }
    }

    /** Gastgeber hat ein anderes Video geöffnet (nächste Folge …): an die Gäste geben */
    private fun hostMediaChanged(item: MediaItem?) {
        if (!Party.isHost || item == null || item.mediaId == Party.hostSrc) return
        val subs = item.localConfiguration?.subtitleConfigurations.orEmpty().map {
            MediaSubtitle(it.uri.toString(), it.label?.toString() ?: "Untertitel", it.language ?: "")
        }
        val dur = player.duration.let { if (it == C.TIME_UNSET || it <= 0) 0.0 else it / 1000.0 }
        Party.setMedia(Party.Source(item.mediaId, item.mediaMetadata.title?.toString() ?: "Video", dur, subs),
            player.playWhenReady, player.currentPosition / 1000.0, player.playbackParameters.speed.toDouble())
    }

    // ------------------------------------------------------------------ Gast: eigene Bedienung

    private fun userAct(a: PartySync.UserAct?) {
        if (a == null || !isGuestMedia) return
        val v = Party.view ?: return
        if (!v.youControl) {
            sync.revert()
            host.partyFeedback("Nur der Gastgeber steuert gerade")
            return
        }
        sync.holdUntil = now() + 3000
        val send = {
            val p = JSONObject()
            if (a.type == "seek") p.put("pos", player.currentPosition / 1000.0) else a.pos?.let { p.put("pos", it) }
            a.rate?.let { p.put("rate", it) }
            Party.act(a.type, p) { r ->
                sync.holdUntil = 0
                r.exceptionOrNull()?.let { host.partyFeedback(it.message ?: "Fehler", 2000) }
            }
        }
        if (a.type == "seek") {
            // mehrere Sprünge kurz nacheinander (Doppeltippen) als einen senden
            pendingSeek?.let { main.removeCallbacks(it) }
            val r = Runnable { pendingSeek = null; send() }
            pendingSeek = r
            main.postDelayed(r, 250)
        } else send()
    }

    // ------------------------------------------------------------------ Player-Ereignisse

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (Party.isHost) { hostReport(false); return }
        if (!isGuestMedia) return
        if (playWhenReady) suspended = false
        else if (suspended) return
        val a = sync.onPlayWhenReady(playWhenReady)
        if (a != null && !playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) {
            // Anruf/andere App: ohne Steuerrecht nur hier anhalten (nicht gegen die andere App ankämpfen)
            if (Party.view?.youControl != true) { suspended = true; return }
        }
        userAct(a)
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        if (reason != Player.DISCONTINUITY_REASON_SEEK && reason != Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) return
        if (Party.isHost) { hostReport(true); return }
        if (!isGuestMedia || reason != Player.DISCONTINUITY_REASON_SEEK) return
        userAct(sync.onSeek(newPosition.positionMs / 1000.0, now()))
    }

    override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
        if (Party.isHost) { hostReport(false); return }
        if (!isGuestMedia) return
        userAct(sync.onRate(playbackParameters.speed.toDouble()))
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        val b = playbackState == Player.STATE_BUFFERING
        if (Party.isHost) {
            if (isHostMedia && b != hostBuf) { hostBuf = b; Party.hostBuffering(b) }
            if (playbackState == Player.STATE_ENDED) hostReport(true)
            return
        }
        if (!isGuestMedia) return
        if (playbackState == Player.STATE_READY) sync.onReady(now())
        if (b != buffering && playbackState != Player.STATE_IDLE) {
            buffering = b
            sendStatus()
        }
    }

    override fun onRenderedFirstFrame() {
        if (isGuestMedia) sync.onReady(now())
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (Party.isHost && reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
            // Untertitel/Dauer stehen erst kurz danach fest
            main.postDelayed({ if (player.currentMediaItem === mediaItem) hostMediaChanged(mediaItem) }, 300)
        }
    }

    /** Video für das Starten einer Runde (aktuelles Video im Player) */
    fun currentSource(): Party.Source? {
        val item = player.currentMediaItem ?: return null
        val subs = item.localConfiguration?.subtitleConfigurations.orEmpty().map {
            MediaSubtitle(it.uri.toString(), it.label?.toString() ?: "Untertitel", it.language ?: "")
        }
        val dur = player.duration.let { if (it == C.TIME_UNSET || it <= 0) 0.0 else it / 1000.0 }
        return Party.Source(item.mediaId, item.mediaMetadata.title?.toString() ?: "Video", dur, subs)
    }

    fun startHost(context: android.content.Context, done: (Result<String>) -> Unit) {
        val src = currentSource() ?: return done(Result.failure(IllegalStateException("Öffne zuerst das Video, das ihr zusammen schauen wollt.")))
        Party.startHost(context, src, hostPlaying(), player.currentPosition / 1000.0, player.playbackParameters.speed.toDouble()) { r ->
            if (r.isSuccess) hostBuf = false
            done(r)
        }
    }
}
