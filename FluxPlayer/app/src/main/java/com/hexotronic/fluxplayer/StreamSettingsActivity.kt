package com.hexotronic.fluxplayer

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hexotronic.fluxplayer.data.Prefs
import com.hexotronic.fluxplayer.lan.InfoFormat
import com.hexotronic.fluxplayer.lan.StreamSettings
import com.hexotronic.fluxplayer.ui.theme.Accent
import com.hexotronic.fluxplayer.ui.theme.FluxTheme
import kotlin.math.roundToInt

/** Übertragungs-Einstellungen der Live-Spiegelung (eigene Seite, aus Live-Ansicht, Senden-Dialog und Einstellungen). */
class StreamSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            FluxTheme {
                Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
                    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { finish() }) { Text("← Zurück") }
                        Text("Übertragung (Live-Spiegelung)", style = MaterialTheme.typography.titleMedium)
                    }
                    StreamSettingsContent()
                }
            }
        }
    }

    companion object {
        fun open(context: Context) = context.startActivity(Intent(context, StreamSettingsActivity::class.java))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StreamSettingsContent() {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    var st by remember { mutableStateOf(prefs.streamSettings) }
    fun save(next: StreamSettings) {
        st = next
        prefs.streamSettings = next
    }

    @Composable
    fun sec(title: String, big: Boolean = false) {
        if (big) HorizontalDivider(Modifier.padding(top = 18.dp))
        Text(
            title,
            style = if (big) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelLarge,
            color = if (big) MaterialTheme.colorScheme.onSurface else Accent,
            modifier = Modifier.padding(top = if (big) 14.dp else 14.dp, bottom = 4.dp)
        )
    }

    @Composable
    fun desc(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

    @Composable
    fun <T> chips(key: String, options: List<T>, label: (T) -> String) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (o in options) FilterChip(selected = st.get(key) == o, onClick = { save(st.with(key, o as Any)) }, label = { Text(label(o)) })
        }
    }

    @Composable
    fun slider(key: String, title: String, min: Int, max: Int, step: Int, fmt: (Int) -> String) {
        var drag by remember(key) { mutableStateOf<Float?>(null) }
        val value = drag?.roundToInt() ?: (st.get(key) as Int)
        sec("$title: ${fmt((value / step) * step)}")
        Slider(
            value = (drag ?: (st.get(key) as Int).toFloat()),
            onValueChange = { drag = it },
            onValueChangeFinished = {
                drag?.let { save(st.with(key, (it / step).roundToInt() * step)) }
                drag = null
            },
            valueRange = min.toFloat()..max.toFloat()
        )
    }

    @Composable
    fun switch(key: String, title: String, sub: String?) {
        Row(Modifier.fillMaxWidth().clickable { save(st.with(key, !(st.get(key) as Boolean))) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title)
                if (sub != null) desc(sub)
            }
            Switch(checked = st.get(key) as Boolean, onCheckedChange = { save(st.with(key, it)) })
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
        desc(
            "Wie die Live-Spiegelung übertragen wird. Senden-Werte gelten, wenn dieses Handy sein Bild schickt (ab dem nächsten Start " +
                "der Spiegelung); Empfangen-Werte, wenn dieses Handy ein Live-Bild zeigt (sofort). Der PC hat eigene Einstellungen."
        )
        sec("Profil")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in StreamSettings.PRESETS.keys) FilterChip(selected = st.preset == p, onClick = { save(st.withPreset(p)) }, label = { Text(StreamSettings.PRESET_NAMES.getValue(p)) })
            if (st.preset == "custom") FilterChip(selected = true, onClick = {}, label = { Text("Eigene") })
        }
        desc("Geringe Latenz: kleiner Puffer, 720p · Ausgewogen: Standard · Flüssig: großer Puffer, jedes Bild wird gezeigt · Beste Qualität: Originalauflösung, höhere Bitrate")

        sec("Senden (dieses Handy)", big = true)
        sec("Bildrate")
        chips("fps", StreamSettings.FPS_CHOICES) { "$it fps" }
        desc("Höchstens so viele Bilder pro Sekunde; bei 90/120-Hz-Displays wird gleichmäßig jedes 2. Bild genommen.")
        sec("Auflösung")
        chips("resolution", StreamSettings.RESOLUTION_CHOICES) { if (it == 0) "Original" else if (it == 2160) "4K" else "${it}p" }
        val dm = context.resources.displayMetrics
        val auto = StreamSettings.encodeSize(dm.widthPixels, dm.heightPixels, st.resolution, 16).let { StreamSettings.autoBitrate(it[0], it[1], st.fps, st.encoderMode) }
        slider("bitrate", "Bitrate", 0, 80, 1) { if (it == 0) "Automatisch (${InfoFormat.rate(auto.toDouble())})" else "$it Mbit/s" }
        switch("adaptive", "Bitrate automatisch anpassen", "Bei Stau im WLAN runter, bei ruhiger Leitung wieder hoch")
        slider("keyframeSec", "Schlüsselbild-Abstand", 1, 30, 1) { "$it s" }
        desc("Schlüsselbilder sind groß (Lastspitzen). Größerer Abstand = gleichmäßiger; Empfänger fordern bei Bedarf ohnehin eins an.")
        sec("Encoder")
        chips("encoderMode", listOf("realtime", "quality")) { if (it == "realtime") "Echtzeit" else "Qualität" }
        desc("Das Handy kodiert immer mit H.264 (Hardware).")
        switch("sendAudio", "Ton übertragen", null)

        sec("Empfangen (Anzeige auf diesem Handy)", big = true)
        sec("Puffer")
        chips("bufferMode", listOf("auto", "fixed")) { if (it == "auto") "Automatisch" else "Fest" }
        if (st.bufferMode == "fixed") {
            slider("bufferMs", "Puffer", 0, 1000, 5) { "$it ms" }
            desc("Feste Verzögerung. Mehr Puffer = robuster gegen WLAN-Schwankungen, aber träger.")
        } else {
            slider("bufferMs", "Start", 0, 1000, 5) { "$it ms" }
            slider("bufferMin", "Minimum", 0, 1000, 5) { "$it ms" }
            slider("bufferMax", "Maximum", 20, 2000, 10) { "$it ms" }
            desc("Wächst bei verspäteten Bildern bis zum Maximum und schrumpft bei ruhigem Netz langsam bis zum Minimum.")
        }
        switch("dropLate", "Verspätete Bilder überspringen", "An: geringe Verzögerung. Aus: jedes Bild wird gezeigt, holt nach Aussetzern langsam auf")
        slider("audioOffsetMs", "Ton-Versatz", -500, 500, 5) { (if (it > 0) "+" else "") + "$it ms" + if (it > 0) " (Ton später)" else if (it < 0) " (Ton früher)" else "" }
        switch("playAudio", "Ton abspielen", null)
        sec("Bild")
        chips("fit", listOf("contain", "cover")) { if (it == "contain") "Einpassen" else "Füllen (Ränder abschneiden)" }
        OutlinedButton(onClick = { save(st.withPreset("balanced")) }, modifier = Modifier.padding(top = 16.dp)) { Text("Auf Standard zurücksetzen") }
    }
}
