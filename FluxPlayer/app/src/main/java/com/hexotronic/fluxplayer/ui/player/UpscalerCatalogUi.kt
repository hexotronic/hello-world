package com.hexotronic.fluxplayer.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.hexotronic.fluxplayer.data.CatalogEntry
import com.hexotronic.fluxplayer.data.CatalogGroup
import com.hexotronic.fluxplayer.data.UpscalerCatalog
import com.hexotronic.fluxplayer.ui.theme.Accent

/** Schlüssel für Downloads über eine eingegebene Adresse (statt Katalog-ID). */
const val CATALOG_URL_KEY = "__url"

/**
 * Upscaler-Katalog: getestete Modelle von den Projektseiten, Laden per Adresse, Links zu den Webseiten.
 * [progress]: laufende Downloads (ID -> 0..1, negativ = unbekannte Größe).
 */
@Composable
fun ColumnScope.UpscalerCatalogContent(
    installed: List<String>,
    active: String?,
    progress: Map<String, Float>,
    message: String?,
    onDownload: (CatalogEntry) -> Unit,
    onUse: (CatalogEntry) -> Unit,
    onDownloadUrl: (String) -> Unit,
    onOpenSite: (String) -> Unit
) {
    Text(
        "Zusätzliche Upscaler direkt von den Projektseiten laden. Alle Einträge wurden mit diesem Player getestet; " +
            "„Aufwand“ ist die Rechenzeit im Vergleich zum eingebauten KI S.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    if (!message.isNullOrBlank()) {
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = if (message.startsWith("✓")) Accent else MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(top = 8.dp)
        )
    }
    for (group in CatalogGroup.entries) {
        Text(
            group.title,
            style = MaterialTheme.typography.labelLarge,
            color = Accent,
            modifier = Modifier.padding(top = 14.dp)
        )
        Text(group.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        UpscalerCatalog.ENTRIES.filter { it.group == group }.forEach { e ->
            CatalogRow(e, e.fileName in installed, active == e.fileName, progress[e.id], onDownload, onUse)
        }
    }

    HorizontalDivider(Modifier.padding(top = 14.dp, bottom = 6.dp))
    Text("Von einer Webseite laden", style = MaterialTheme.typography.labelLarge, color = Accent)
    var url by remember { mutableStateOf("") }
    val busy = progress[CATALOG_URL_KEY]
    OutlinedTextField(
        value = url,
        onValueChange = { url = it },
        label = { Text("Adresse eines .glsl/.hook-Shaders") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (url.isNotBlank() && busy == null) onDownloadUrl(url) }),
        modifier = Modifier.fillMaxWidth()
    )
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
        Button(onClick = { onDownloadUrl(url) }, enabled = url.isNotBlank() && busy == null) {
            Text(if (busy != null) "Wird geladen…" else "Herunterladen")
        }
        if (busy != null) {
            ProgressBar(busy, Modifier.padding(start = 12.dp).weight(1f))
        }
    }
    Text(
        "GitHub-Links (auch …/blob/…), Gists, GitLab, Codeberg und direkte Datei-Links. Tipp: Im Browser auf einen " +
            "Shader-Link lange drücken → „Teilen“ → FluxPlayer. Unterstützt: mpv-Shader für MAIN/LUMA; Compute-Shader " +
            "(z. B. CuNNy, neue ArtCNN-Versionen) laufen hier nicht – ArtCNN gibt es oben im Katalog als passende Version.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Text("Webseiten", style = MaterialTheme.typography.labelLarge, color = Accent, modifier = Modifier.padding(top = 12.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        UpscalerCatalog.SITES.forEach { site ->
            AssistChip(onClick = { onOpenSite(site.url) }, label = { Text(site.name) })
        }
    }
}

@Composable
private fun CatalogRow(
    e: CatalogEntry,
    isInstalled: Boolean,
    isActive: Boolean,
    progress: Float?,
    onDownload: (CatalogEntry) -> Unit,
    onUse: (CatalogEntry) -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(e.name, fontWeight = FontWeight.SemiBold)
                Text(
                    "${e.speedLabel} · Aufwand ${e.costLabel} · ${sizeLabel(e.sizeKb)} · ${e.license}",
                    style = MaterialTheme.typography.bodySmall,
                    color = Accent
                )
            }
            when {
                progress != null -> Unit
                isActive -> TextButton(onClick = {}, enabled = false) { Text("Aktiv") }
                isInstalled -> OutlinedButton(onClick = { onUse(e) }) { Text("Verwenden") }
                else -> Button(onClick = { onDownload(e) }) { Text("Laden") }
            }
        }
        Text(
            e.description + " Quelle: ${e.project}.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (progress != null) ProgressBar(progress, Modifier.fillMaxWidth().padding(top = 4.dp))
    }
}

@Composable
private fun ProgressBar(p: Float, modifier: Modifier) {
    if (p < 0f) LinearProgressIndicator(modifier = modifier.width(120.dp))
    else LinearProgressIndicator(progress = { p.coerceIn(0f, 1f) }, modifier = modifier.width(120.dp))
}

private fun sizeLabel(kb: Int): String =
    if (kb >= 1024) String.format(java.util.Locale.GERMANY, "%.1f MB", kb / 1024f) else "$kb KB"
