package com.hexotronic.fluxplayer.ui.home

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hexotronic.fluxplayer.PlayerActivity
import com.hexotronic.fluxplayer.party.Party

/** Einladung annehmen und im Player mitschauen */
fun joinParty(context: Context, text: String) {
    Party.join(context, text) { r ->
        r.onSuccess { PlayerActivity.playParty(context) }
            .onFailure { Toast.makeText(context, it.message ?: "Beitreten fehlgeschlagen", Toast.LENGTH_LONG).show() }
    }
}

/** Netzwerk-Seite: „Gemeinsam schauen“ – Einladung annehmen, Runden auf eigenen Geräten */
@Composable
fun PartyCard() {
    val context = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(Unit) { Party.loadNearby() }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Groups, null)
                Spacer(Modifier.width(10.dp))
                Text("Gemeinsam schauen", style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Eine Runde startest du im Player (Schnellmenü → Gemeinsam schauen). Hier nimmst du eine Einladung an – " +
                    "übers WLAN oder über NordVPN-Meshnet/Tailscale.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = text, onValueChange = { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("http://…/party/…") }, label = { Text("Einladung") },
                trailingIcon = {
                    IconButton(onClick = {
                        val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                            .primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                        if (!clip.isNullOrBlank()) text = clip.trim()
                    }) { Icon(Icons.Rounded.ContentPaste, "Einfügen") }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (text.isNotBlank()) joinParty(context, text) })
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { joinParty(context, text) }, enabled = text.isNotBlank() && !Party.busy) { Text("Beitreten") }
                if (Party.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
            val near = Party.nearby.orEmpty()
            if (near.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("Laufende Runden auf deinen Geräten", style = MaterialTheme.typography.labelLarge)
                near.forEach { n ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(n.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(n.title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(onClick = { joinParty(context, n.invite) }, enabled = !Party.busy) { Text("Mitschauen") }
                    }
                }
            }
        }
    }
}
