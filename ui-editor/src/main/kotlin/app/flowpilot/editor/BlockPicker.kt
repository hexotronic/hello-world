package app.flowpilot.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import app.flowpilot.editor.style.LocalNeon
import app.flowpilot.editor.style.NeonDivider
import app.flowpilot.editor.style.neonCanvas
import app.flowpilot.editor.style.neonGlow
import app.flowpilot.editor.style.neonShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockRegistry

/** Blocks whose name or description contains [query] (case-insensitive), grouped by category. */
fun filterBlocks(registry: BlockRegistry, query: String): Map<BlockCategory, List<BlockDefinition>> {
    val q = query.trim()
    return BlockCategory.entries.associateWith { category ->
        registry.byCategory()[category].orEmpty().filter {
            q.isEmpty() || it.displayName.contains(q, ignoreCase = true) || it.description.contains(q, ignoreCase = true)
        }
    }.filterValues { it.isNotEmpty() }
}

/** Full-screen block picker with search and collapsible categories (as in Automate). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlockPickerDialog(
    registry: BlockRegistry,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var expanded by remember { mutableStateOf(setOf<BlockCategory>()) }
    val groups = filterBlocks(registry, query)

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.fillMaxSize().neonCanvas(),
            color = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column {
                TopAppBar(
                    title = { Text(stringResource(R.string.picker_title)) },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.block_close))
                        }
                    },
                )
                NeonDivider()
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.picker_search)) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
                if (groups.isEmpty()) {
                    Text(
                        stringResource(R.string.picker_none),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(24.dp),
                    )
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    for ((category, blocks) in groups) {
                        val open = query.isNotBlank() || category in expanded
                        item(key = "h-${category.name}") {
                            ListItem(
                                headlineContent = { Text(category.displayName, style = MaterialTheme.typography.titleMedium) },
                                leadingContent = { CategoryDot(category) },
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(stringResource(R.string.picker_count, blocks.size), style = MaterialTheme.typography.labelMedium)
                                        Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null)
                                    }
                                },
                                modifier = Modifier.clickable {
                                    expanded = if (category in expanded) expanded - category else expanded + category
                                },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        if (open) {
                            items(blocks, key = { it.typeId }) { def ->
                                ListItem(
                                    leadingContent = {
                                        Icon(
                                            BlockIcons.of(def.typeId, def.category),
                                            contentDescription = null,
                                            tint = EditorColors.category(def.category, LocalNeon.current.dark),
                                        )
                                    },
                                    headlineContent = {
                                        Text(
                                            def.displayName,
                                            textDecoration = if (def.deprecated) TextDecoration.LineThrough else null,
                                        )
                                    },
                                    supportingContent = { Text(def.description, maxLines = 2) },
                                    modifier = Modifier
                                        .clickable { onPick(def.typeId) }
                                        .padding(start = 24.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Category icon in a small glowing cut-corner tile. */
@Composable
internal fun CategoryDot(category: BlockCategory) {
    val neon = LocalNeon.current
    val color = EditorColors.category(category, neon.dark)
    val shape = neonShape(6.dp)
    Box(
        Modifier
            .size(34.dp)
            .neonGlow(color, shape, neon.glow * 0.6f, 6.dp)
            .clip(shape)
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.8f), shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(BlockIcons.of(category), contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
    }
}
