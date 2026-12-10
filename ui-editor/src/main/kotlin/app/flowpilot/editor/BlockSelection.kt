package app.flowpilot.editor

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.flowpilot.editor.style.neonCheckboxColors
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.model.Block
import app.flowpilot.model.Flow

/**
 * Blocks copied in the selection mode (Automate video V10: "Copied a block"). Lives as long as
 * the app process, so blocks can be pasted into another flow.
 */
object BlockClipboard {
    var blocks: List<Block> by mutableStateOf(emptyList())
}

/** Selection helpers of the editor's selection mode. */
object BlockSelection {
    /**
     * Privileges the blocks of [flow] use, by name (the permission's rationale, e.g. "read call
     * log"), in the order of first use.
     */
    fun privileges(flow: Flow, registry: BlockRegistry): List<String> =
        flow.blocks.sortedBy { it.id }.flatMap { b -> registry[b.type]?.permissions.orEmpty().map { it.rationale } }.distinct()

    /** Privilege names used by the blocks [ids]. */
    fun privilegesOf(flow: Flow, registry: BlockRegistry, ids: Set<Int>): Set<String> =
        flow.blocks.filter { it.id in ids }.flatMap { b -> registry[b.type]?.permissions.orEmpty().map { it.rationale } }.toSet()

    /** Blocks that use at least one of the privileges [names]. */
    fun blocksUsing(flow: Flow, registry: BlockRegistry, names: Set<String>): Set<Int> =
        flow.blocks.filter { b -> registry[b.type]?.permissions.orEmpty().any { it.rationale in names } }.map { it.id }.toSet()
}

/**
 * "By privilege usage" of the selection mode (Automate 1.45.1, video V10): a list of check boxes,
 * CANCEL and SELECT. SELECT selects every block using a checked privilege.
 */
@Composable
fun SelectByPrivilegeDialog(
    privileges: List<String>,
    initiallyChecked: Set<String>,
    onSelect: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var checked by remember { mutableStateOf(initiallyChecked) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = { onSelect(checked) }, enabled = checked.isNotEmpty()) {
                Text(stringResource(R.string.selection_select).uppercase())
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel).uppercase()) }
        },
        text = {
            if (privileges.isEmpty()) {
                Text(stringResource(R.string.selection_no_privileges), style = MaterialTheme.typography.bodyLarge)
            } else {
                LazyColumn(Modifier.heightIn(max = 480.dp)) {
                    items(privileges) { name ->
                        val on = name in checked
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .toggleable(on, role = Role.Checkbox) { checked = if (it) checked + name else checked - name }
                                .padding(vertical = 6.dp),
                        ) {
                            Checkbox(checked = on, onCheckedChange = null, colors = neonCheckboxColors())
                            Column(Modifier.padding(start = 16.dp)) {
                                Text(name, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
            }
        },
    )
}
