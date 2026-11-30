package io.github.hexotronic.lauscher.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.hexotronic.lauscher.ui.MainViewModel
import io.github.hexotronic.lauscher.ui.components.ClickRow
import io.github.hexotronic.lauscher.ui.components.SwitchRow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val TIME = DateTimeFormatter.ofPattern("dd.MM. HH:mm")
private val FILES = arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*")

/**
 * "Cloud-Abgleich": the analyses travel through one file in Google Drive to the listener's other
 * devices (phones, tablets, Lauscher for Windows); music pieces through a file of their own.
 */
@Composable
fun CloudSyncSection(vm: MainViewModel) {
    val cloud by vm.cloud.collectAsStateWithLifecycle()
    val libraryInstalled by vm.libraryInstalled.collectAsStateWithLifecycle()

    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
        if (uri != null) vm.cloudLink(uri)
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) vm.cloudLink(uri)
    }
    val exportMusic = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
        if (uri != null) vm.cloudExportMusic(uri)
    }
    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) vm.cloudImport(uri)
    }

    Text(
        "Szenen, Abschriften, deine Korrekturen und Buchtexte über eine Datei in Google Drive mit deinen anderen " +
            "Geräten teilen – auch mit Lauscher für Windows. So kann zum Beispiel der PC ein Buch analysieren und das Handy " +
            "spielt die passende Musik. Im Dateidialog „Drive“ wählen (am PC: den Google-Drive-Ordner).",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )

    if (cloud.linkedUri == null) {
        ClickRow("Abgleich-Datei in Google Drive anlegen", "Auf dem ersten Gerät – danach auf den anderen „Vorhandene Datei verbinden“") {
            create.launch("Lauscher-Abgleich.zip")
        }
        ClickRow("Vorhandene Abgleich-Datei verbinden", "Die Datei, die ein anderes Gerät in Google Drive angelegt hat") {
            pick.launch(FILES)
        }
    } else {
        val last = if (cloud.lastSyncAt > 0) {
            Instant.ofEpochMilli(cloud.lastSyncAt).atZone(ZoneId.systemDefault()).format(TIME)
        } else {
            "noch nie"
        }
        ClickRow(
            "Jetzt abgleichen",
            "„${cloud.linkedName ?: "Lauscher-Abgleich.zip"}“ · zuletzt: $last" + (cloud.lastResult?.let { "\n$it" } ?: ""),
            enabled = cloud.running == null,
        ) { vm.cloudSync() }
        if (cloud.missingMusic.isNotEmpty()) {
            val mb = (vm.cloudMissingMusicBytes() + 500_000) / 1_000_000
            ClickRow(
                "${cloud.missingMusic.size} Musikstücke vom anderen Gerät laden",
                "Aus denselben freien Quellen, zusammen etwa $mb MB",
            ) { vm.cloudLoadMissingMusic() }
        }
        SwitchRow("Automatisch abgleichen", "Beim Öffnen und Schließen der App (höchstens alle 10 Minuten)", cloud.auto) { vm.setCloudAuto(it) }
        ClickRow("Verbindung lösen", "Die Datei in der Cloud bleibt erhalten") { vm.cloudUnlink() }
    }
    cloud.running?.let { what ->
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
            Text(what, style = MaterialTheme.typography.bodySmall)
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        }
    }
    cloud.lastError?.let {
        Text(
            "Letzter Abgleich fehlgeschlagen: $it",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }

    ClickRow(
        "Musikstücke in die Cloud legen",
        if (libraryInstalled.isEmpty()) {
            "Noch keine Stücke geladen"
        } else {
            "${libraryInstalled.size} Stücke als eigene Datei – auf dem anderen Gerät mit „Lauscher-Datei einspielen“ holen"
        },
        enabled = libraryInstalled.isNotEmpty() && cloud.running == null,
    ) { exportMusic.launch("Lauscher-Musik.zip") }
    ClickRow("Lauscher-Datei einspielen", "Musikstücke oder Analysen aus einer Datei übernehmen, ohne sie zu verbinden", enabled = cloud.running == null) {
        importFile.launch(FILES)
    }
}
