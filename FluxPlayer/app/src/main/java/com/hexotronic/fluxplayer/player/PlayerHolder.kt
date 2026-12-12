package com.hexotronic.fluxplayer.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import com.hexotronic.fluxplayer.data.DecoderPreference
import com.hexotronic.fluxplayer.data.MediaEntry
import com.hexotronic.fluxplayer.data.Prefs
import com.hexotronic.fluxplayer.net.StreamResolver
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.DecoderManager
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.DecoderMode
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegMediaSourceFactory
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.TimeUnit

/** HTTP-Header des aktuell abgespielten Eintrags (Referer, User-Agent …). */
object HeaderStore {
    @Volatile var headers: Map<String, String> = emptyMap()
}

/**
 * Prozessweiter ExoPlayer (wird von Activity und MediaSessionService gemeinsam genutzt).
 */
@OptIn(UnstableApi::class)
object PlayerHolder {
    private var player: ExoPlayer? = null
    var decoderManager: DecoderManager? = null
        private set

    const val EXTRA_HEADERS_KEYS = "flux.headerKeys"
    const val EXTRA_HEADERS_VALUES = "flux.headerValues"
    const val EXTRA_FFMPEG = "flux.ffmpeg"

    private var sources: DataSource.Factory? = null

    /**
     * Datenquellen des Players: Dateien, content://, http(s) mit Kopfzeilen des aktuellen Eintrags, nas:// (SMB/WebDAV).
     * Ohne VPN keine Verbindung zu Internet-Adressen, wenn „Web-Videos nur mit VPN“ an ist. Auch für die VLC-Brücke.
     */
    @Synchronized
    fun dataSources(context: Context): DataSource.Factory {
        sources?.let { return it }
        val app = context.applicationContext
        val prefs = Prefs(app)
        val ok = OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            // „Web-Videos nur mit VPN“: ohne VPN gar keine Verbindung zu Internet-Adressen (auch kein Vorpuffern)
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                if (!com.hexotronic.fluxplayer.net.VpnMonitor.allowsConnection(app, url)) throw com.hexotronic.fluxplayer.net.VpnBlockedException(url)
                chain.proceed(chain.request())
            }
            .build()
        val http = OkHttpDataSource.Factory(ok).setUserAgent(prefs.userAgent)
        val withHeaders = ResolvingDataSource.Factory(http) { spec ->
            if (!com.hexotronic.fluxplayer.net.VpnMonitor.allowsConnection(app, spec.uri.toString())) {
                throw com.hexotronic.fluxplayer.net.VpnBlockedException(spec.uri.toString())
            }
            val h = HeaderStore.headers
            if (h.isEmpty()) spec else spec.withAdditionalHeaders(h)
        }
        // nas:// (SMB/WebDAV vom NAS) direkt lesen, alles andere wie gehabt
        val f: DataSource.Factory = com.hexotronic.fluxplayer.nas.NasAwareDataSource.Factory(app, DefaultDataSource.Factory(app, withHeaders))
        sources = f
        return f
    }

    fun get(context: Context): ExoPlayer {
        player?.let { return it }
        val app = context.applicationContext
        val prefs = Prefs(app)
        val dataSourceFactory = dataSources(app)

        val extractors = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setConstantBitrateSeekingAlwaysEnabled(true)
            .setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                    DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
            )
        val defaultSources = DefaultMediaSourceFactory(dataSourceFactory, extractors)
        val sources = FluxMediaSourceFactory(defaultSources, FfmpegMediaSourceFactory(dataSourceFactory))

        val dm = DecoderManager(modeFor(prefs.decoder), DecoderMode.AUTO)
        decoderManager = dm
        // Ton: Dialog-Stufe und Versatz je Ausgabegerät (Bluetooth) von Anfang an
        DialogBoost.level = prefs.dialogLevel
        AudioOutput.start(app)
        val renderers = FluxRenderersFactory(app)
            .setDecoderManager(dm)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

        val trackSelector = DefaultTrackSelector(app).apply {
            parameters = buildUponParameters()
                .setPreferredAudioLanguage(Locale.getDefault().language)
                .setPreferredTextLanguage(Locale.getDefault().language)
                .setSelectUndeterminedTextLanguage(false)
                .build()
        }

        val big = prefs.largeBuffer
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                if (big) 60_000 else 25_000,
                if (big) 180_000 else 60_000,
                1_500,
                3_000
            )
            .build()

        val p = ExoPlayer.Builder(app, renderers)
            .setMediaSourceFactory(sources)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(prefs.seekStepSeconds * 1000L)
            .setSeekForwardIncrementMs(prefs.seekStepSeconds * 1000L)
            .build()
        // Die Bildrate bestimmt der Renderer (Frame-Generierung bis 120 Hz); der Player soll das Display nicht auf die
        // Video-fps (z. B. 30/60) herunterstimmen – MediaTek-Systeme folgen sonst dieser Stimme
        p.videoChangeFrameRateStrategy = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
        dm.attach(p)
        player = p
        return p
    }

    fun setDecoder(pref: DecoderPreference) {
        decoderManager?.selectVideoDecoder(modeFor(pref))
    }

    private fun modeFor(pref: DecoderPreference): DecoderMode = when (pref) {
        DecoderPreference.AUTO -> DecoderMode.AUTO
        DecoderPreference.HARDWARE -> DecoderMode.HARDWARE
        DecoderPreference.SOFTWARE -> DecoderMode.FFMPEG
    }

    fun buildMediaItem(entry: MediaEntry): MediaItem {
        val extras = android.os.Bundle().apply {
            putStringArray(EXTRA_HEADERS_KEYS, entry.headers.keys.toTypedArray())
            putStringArray(EXTRA_HEADERS_VALUES, entry.headers.values.toTypedArray())
            val ext = StreamResolver.extensionOf(entry.uri)
            putBoolean(EXTRA_FFMPEG, entry.forceFfmpeg || ext in StreamResolver.FFMPEG_EXT)
        }
        val builder = MediaItem.Builder()
            .setUri(Uri.parse(entry.uri))
            .setMediaId(entry.uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(entry.title)
                    .setDisplayTitle(entry.title)
                    .setExtras(extras)
                    .build()
            )
        entry.mimeType?.let { builder.setMimeType(it) }
        val subs = ArrayList<MediaItem.SubtitleConfiguration>()
        fun subMime(sub: String) = when (StreamResolver.extensionOf(sub)) {
            "vtt" -> MimeTypes.TEXT_VTT
            "ssa", "ass" -> MimeTypes.TEXT_SSA
            "ttml", "xml", "dfxp" -> MimeTypes.APPLICATION_TTML
            else -> MimeTypes.APPLICATION_SUBRIP
        }
        entry.subtitleUri?.takeIf { it.isNotBlank() }?.let { sub ->
            subs.add(
                MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub))
                    .setMimeType(subMime(sub))
                    .setLabel("Vom Medienserver")
                    .setSelectionFlags(androidx.media3.common.C.SELECTION_FLAG_DEFAULT)
                    .build()
            )
        }
        entry.subtitles.forEachIndexed { i, s ->
            subs.add(
                MediaItem.SubtitleConfiguration.Builder(Uri.parse(s.uri))
                    .setMimeType(subMime(s.uri))
                    .setLabel(s.label)
                    .apply { langCode(s.lang)?.let { setLanguage(it) } }
                    .setSelectionFlags(if (i == 0 && subs.isEmpty()) androidx.media3.common.C.SELECTION_FLAG_DEFAULT else 0)
                    .setId("sub$i")
                    .build()
            )
        }
        if (subs.isNotEmpty()) builder.setSubtitleConfigurations(subs)
        return builder.build()
    }

    private fun langCode(name: String): String? = when (name) {
        "Deutsch" -> "de"; "Englisch" -> "en"; "Französisch" -> "fr"; "Spanisch" -> "es"; "Italienisch" -> "it"; "Japanisch" -> "ja"
        "Niederländisch" -> "nl"; "Polnisch" -> "pl"; "Portugiesisch" -> "pt"; "Russisch" -> "ru"; "Türkisch" -> "tr"; "Chinesisch" -> "zh"
        "Koreanisch" -> "ko"; "Arabisch" -> "ar"; "Schwedisch" -> "sv"; else -> null
    }

    fun headersOf(item: MediaItem?): Map<String, String> {
        val extras = item?.mediaMetadata?.extras ?: return emptyMap()
        val k = extras.getStringArray(EXTRA_HEADERS_KEYS) ?: return emptyMap()
        val v = extras.getStringArray(EXTRA_HEADERS_VALUES) ?: return emptyMap()
        return k.indices.associate { k[it] to (v.getOrNull(it) ?: "") }
    }

    fun withFfmpeg(item: MediaItem): MediaItem {
        val extras = android.os.Bundle(item.mediaMetadata.extras ?: android.os.Bundle())
        extras.putBoolean(EXTRA_FFMPEG, true)
        return item.buildUpon()
            .setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build())
            .build()
    }

    fun usesFfmpeg(item: MediaItem?): Boolean = item?.mediaMetadata?.extras?.getBoolean(EXTRA_FFMPEG) == true
}

/** Wählt pro Eintrag zwischen ExoPlayer-Extraktoren und dem FFmpeg-Extraktor (AVI/WMV/RMVB …). */
@OptIn(UnstableApi::class)
class FluxMediaSourceFactory(
    private val default: DefaultMediaSourceFactory,
    private val ffmpeg: FfmpegMediaSourceFactory
) : MediaSource.Factory {

    override fun setDrmSessionManagerProvider(drmSessionManagerProvider: DrmSessionManagerProvider): MediaSource.Factory {
        default.setDrmSessionManagerProvider(drmSessionManagerProvider)
        return this
    }

    override fun setLoadErrorHandlingPolicy(loadErrorHandlingPolicy: LoadErrorHandlingPolicy): MediaSource.Factory {
        default.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
        return this
    }

    override fun getSupportedTypes(): IntArray = default.supportedTypes

    override fun createMediaSource(mediaItem: MediaItem): MediaSource =
        if (PlayerHolder.usesFfmpeg(mediaItem)) ffmpeg.createMediaSource(mediaItem)
        else default.createMediaSource(mediaItem)
}

/**
 * Renderer-Factory mit Ton-Abgriff für die Live-Spiegelung: Der Abgriff sitzt hinter der Tempo-Anpassung,
 * damit der gespiegelte Ton auch bei 2× oder Zeitlupe zum Bild passt.
 */
@OptIn(UnstableApi::class)
class FluxRenderersFactory(context: Context) : NextRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): androidx.media3.exoplayer.audio.AudioSink? {
        val inner = androidx.media3.exoplayer.audio.DefaultAudioSink.DefaultAudioProcessorChain()
        val loudness: androidx.media3.common.audio.AudioProcessor = LoudnessProcessor()
        val dialog: androidx.media3.common.audio.AudioProcessor = DialogProcessor()
        val chain = object : androidx.media3.common.audio.AudioProcessorChain {
            // Dialog verstärken und Lautstärke angleichen vor Tempo-Anpassung und Spiegel-Abgriff
            override fun getAudioProcessors(): Array<androidx.media3.common.audio.AudioProcessor> =
                arrayOf(dialog, loudness) + inner.audioProcessors + com.hexotronic.fluxplayer.lan.MirrorAudio.tee
            override fun applyPlaybackParameters(playbackParameters: androidx.media3.common.PlaybackParameters) = inner.applyPlaybackParameters(playbackParameters)
            override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean) = inner.applySkipSilenceEnabled(skipSilenceEnabled)
            override fun getMediaDuration(playoutDuration: Long) = inner.getMediaDuration(playoutDuration)
            override fun getSkippedOutputFrameCount() = inner.skippedOutputFrameCount
        }
        val sink = androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
            .setAudioProcessorChain(chain)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .build()
        // misst die Ausgabe-Verzögerung, damit Bild und Ton beim Spiegeln synchron beim Empfänger ankommen
        val latency = com.hexotronic.fluxplayer.lan.MirrorAudio.latency
        return object : androidx.media3.exoplayer.audio.ForwardingAudioSink(sink) {
            override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
                val p = super.getCurrentPositionUs(sourceEnded)
                if (p == androidx.media3.exoplayer.audio.AudioSink.CURRENT_POSITION_NOT_SET) return p
                latency.position(p, System.nanoTime() / 1000)
                // Ton-Versatz: die Uhr, nach der das Bild läuft, verschieben (Ton früher = Bild später, z. B. Bluetooth)
                val shift = AudioOutput.clockShiftUs(playbackParameters.speed)
                return if (shift == 0L) p else maxOf(0L, p + shift)
            }

            override fun handleBuffer(buffer: java.nio.ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
                if (com.hexotronic.fluxplayer.lan.MirrorAudio.sink != null) latency.input(presentationTimeUs, System.nanoTime() / 1000, playbackParameters.speed)
                return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
            }

            override fun flush() {
                latency.reset()
                super.flush()
            }
        }
    }
}
