package app.flowpilot.ui.dialog

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.flowpilot.R
import app.flowpilot.blocks.DialogRequest
import app.flowpilot.blocks.DialogResult
import app.flowpilot.icons.IconCatalog
import app.flowpilot.icons.IconProvider

/** Icon names matching [query]: every word must occur in the name ("_" counts as a space). */
internal fun filterIcons(names: Collection<String>, query: String): List<String> {
    val words = query.lowercase().split(' ', '_').filter { it.isNotBlank() }
    return names.filter { name -> words.all { it in name } }
}

/**
 * Icon pick? (RESEARCH §36): FlowPilot's own icon set as a searchable grid. The chosen icon is
 * answered as content URI of [IconProvider]; [DialogRequest.IconPick.initial] is preselected.
 */
@Composable
internal fun IconDialog(request: DialogRequest.IconPick, onAnswer: (DialogResult) -> Unit) {
    val packageName = LocalContext.current.packageName
    var selected by remember(request) { mutableStateOf(IconProvider.nameOf(request.initial)) }
    var query by remember(request) { mutableStateOf("") }
    val names = remember(query) { filterIcons(IconCatalog.icons.keys, query) }
    // opens scrolled to the preselected icon
    val grid = rememberLazyGridState(
        initialFirstVisibleItemIndex = remember(request) { IconCatalog.icons.keys.indexOf(selected).coerceAtLeast(0) },
    )

    OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        label = { Text(stringResource(R.string.dialog_icon_search)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    if (names.isEmpty()) {
        Text(
            stringResource(R.string.dialog_icon_none),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(52.dp),
        state = grid,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 320.dp),
    ) {
        items(names, key = { it }) { name ->
            val chosen = name == selected
            val shape = RoundedCornerShape(10.dp)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .padding(3.dp)
                    .aspectRatio(1f)
                    .clip(shape)
                    .border(
                        if (chosen) 2.dp else 1.dp,
                        if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.3f),
                        shape,
                    )
                    .clickable { selected = name }
                    .semantics { contentDescription = name.replace('_', ' ') },
            ) {
                Icon(
                    IconCatalog.icons.getValue(name),
                    contentDescription = null,
                    tint = if (chosen) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(26.dp),
                )
            }
        }
    }
    Text(
        selected?.replace('_', ' ') ?: "",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Buttons(
        onCancel = { onAnswer(DialogResult.Cancelled) },
        ok = { selected?.let { onAnswer(DialogResult.Text(IconProvider.uriOf(packageName, it))) } },
        okEnabled = selected != null,
    )
}
