package app.flowpilot.editor

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import app.flowpilot.editor.style.LocalNeon
import app.flowpilot.editor.style.NeonDivider
import app.flowpilot.editor.style.NeonFab
import app.flowpilot.editor.style.neonCheckboxColors
import app.flowpilot.editor.style.neonTextShadow
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Everything the editor screen can ask its owner to do. Implemented by the app's ViewModel. */
interface FlowEditorActions {
    fun undo()
    fun redo()
    fun addBlock(type: String, x: Double, y: Double): Int?
    fun moveBlock(id: Int, x: Double, y: Double)
    fun connect(from: Int, port: Port, to: Int)
    fun disconnect(from: Int, port: Port)

    /** Moves all connections leading into [target] to [newTarget]; null deletes them. */
    fun retargetIncoming(target: Int, newTarget: Int?)
    fun updateBlock(block: Block)
    fun deleteBlock(id: Int)
    fun duplicateBlock(id: Int)
    fun renameVariable(from: String, to: String)
    fun setProperties(title: String, description: String)
    fun setLocked(locked: Boolean)
}

/** Which dialog the editor currently shows. */
private sealed interface EditorDialog {
    data object Picker : EditorDialog
    data class Edit(val blockId: Int) : EditorDialog
    data class Menu(val blockId: Int) : EditorDialog
    data object GoTo : EditorDialog
    data object Variables : EditorDialog
    data object Properties : EditorDialog
}

/** The flowchart editor: top bar with undo/redo and menu, canvas, and an add-block button. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlowEditorScreen(
    state: EditorState,
    registry: BlockRegistry,
    actions: FlowEditorActions,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewport = rememberViewportState()
    val density = LocalDensity.current.density
    var dialog by remember { mutableStateOf<EditorDialog?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var highlighted by remember { mutableStateOf<Int?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val flow = state.flow
    val issueCount = state.issues.values.sumOf { it.size }
    val problemsText = if (issueCount > 0) stringResource(R.string.editor_problems, issueCount) else null
    val lockedText = stringResource(R.string.editor_locked)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    /**
     * Title of the contextual bar while something is dragged (Automate: "A connection",
     * "2 connections", "“Delay” block"); null = no drag.
     */
    var dragging by remember { mutableStateOf<String?>(null) }

    /** Every edit is confirmed with an UNDO snackbar, as in Automate. */
    fun confirm(message: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val result = snackbar.showSnackbar(
                message,
                actionLabel = context.getString(R.string.editor_undo_action),
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) actions.undo()
        }
    }

    fun connections(n: Int) = context.resources.getQuantityString(R.plurals.editor_connections, n, n)

    fun blockName(id: Int) = flow.block(id)?.let { registry[it.type]?.displayName ?: it.type }.orEmpty()

    LaunchedEffect(highlighted) {
        if (highlighted != null) {
            delay(2_000)
            highlighted = null
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            Column {
                val dragTitle = dragging
                if (dragTitle != null) {
                    // contextual bar while a block or connection is dragged; dropping onto it deletes
                    TopAppBar(
                        title = { Text(dragTitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        actions = {
                            TextButton(onClick = {}, enabled = false) {
                                Icon(Icons.Default.Delete, contentDescription = null)
                                Text(stringResource(R.string.editor_delete).uppercase())
                            }
                        },
                    )
                    NeonDivider()
                    return@Column
                }
                TopAppBar(
                    title = {
                        Text(
                            flow.title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleLarge.copy(
                                shadow = neonTextShadow(MaterialTheme.colorScheme.primary, LocalNeon.current.glow * 0.6f),
                            ),
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.editor_back))
                        }
                    },
                    actions = {
                        if (state.locked) {
                            Icon(Icons.Default.Lock, contentDescription = lockedText)
                        }
                        IconButton(onClick = actions::undo, enabled = state.canUndo && !state.locked) {
                            Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = stringResource(R.string.editor_undo))
                        }
                        IconButton(onClick = actions::redo, enabled = state.canRedo && !state.locked) {
                            Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = stringResource(R.string.editor_redo))
                        }
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.editor_more))
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.editor_lock)) },
                                    trailingIcon = { Checkbox(checked = state.locked, onCheckedChange = null, colors = neonCheckboxColors()) },
                                    onClick = {
                                        menuOpen = false
                                        actions.setLocked(!state.locked)
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.editor_go_to)) },
                                    onClick = { menuOpen = false; dialog = EditorDialog.GoTo },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.editor_variables)) },
                                    onClick = { menuOpen = false; dialog = EditorDialog.Variables },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.editor_properties)) },
                                    onClick = { menuOpen = false; dialog = EditorDialog.Properties },
                                )
                            }
                        }
                    },
                )
                NeonDivider()
            }
        },
        floatingActionButton = {
            if (!state.locked) {
                NeonFab(Icons.Default.Add, stringResource(R.string.editor_add_block), onClick = { dialog = EditorDialog.Picker })
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        FlowchartCanvas(
            state = state,
            registry = registry,
            viewport = viewport,
            highlightedBlock = highlighted,
            onBlockClick = { dialog = EditorDialog.Edit(it) },
            onBlockLongClick = { dialog = EditorDialog.Menu(it) },
            onMoveBlock = { id, x, y ->
                val before = flow.block(id)
                val after = FlowEdits.moveBlock(flow, id, x, y)
                if (before != null && after != flow) {
                    actions.moveBlock(id, x, y)
                    confirm(context.getString(R.string.editor_moved_block, blockName(id)))
                }
            },
            onConnect = { from, port, to ->
                val was = flow.block(from)?.exits?.get(port)
                actions.connect(from, port, to)
                when {
                    was == null -> confirm(context.getString(R.string.editor_added))
                    was != to -> confirm(context.resources.getQuantityString(R.plurals.editor_moved, 1, 1))
                }
            },
            onDisconnect = { from, port ->
                if (flow.block(from)?.exits?.containsKey(port) == true) {
                    actions.disconnect(from, port)
                    confirm(context.resources.getQuantityString(R.plurals.editor_deleted, 1, 1))
                }
            },
            onRetarget = { target, newTarget ->
                val n = FlowEdits.incoming(flow, target).size
                actions.retargetIncoming(target, newTarget)
                val text = if (newTarget == null) R.plurals.editor_deleted else R.plurals.editor_moved
                confirm(context.resources.getQuantityString(text, n, n))
            },
            onConnectionDrag = { n -> dragging = n?.let(::connections) },
            onBlockDrag = { id -> dragging = id?.let { context.getString(R.string.editor_block_drag, blockName(it)) } },
            onDeleteBlock = { id ->
                val name = blockName(id)
                actions.deleteBlock(id)
                confirm(context.getString(R.string.editor_deleted_block, name))
            },
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
        )
    }

    LaunchedEffect(problemsText) {
        if (problemsText != null) snackbar.showSnackbar(problemsText)
    }

    when (val d = dialog) {
        null -> Unit
        EditorDialog.Picker -> BlockPickerDialog(
            registry = registry,
            onPick = { type ->
                val center = viewport.center(density)
                val id = actions.addBlock(
                    type,
                    (center.x - FlowLayout.BLOCK_WIDTH / 2).toDouble(),
                    (center.y - FlowLayout.BLOCK_HEIGHT / 2).toDouble(),
                )
                dialog = id?.let { EditorDialog.Edit(it) }
            },
            onDismiss = { dialog = null },
        )
        is EditorDialog.Edit -> {
            val block = flow.block(d.blockId)
            if (block == null) {
                dialog = null
            } else {
                BlockEditorDialog(
                    block = block,
                    definition = registry[block.type],
                    variables = state.variables,
                    issues = state.issues[block.id].orEmpty(),
                    readOnly = state.locked,
                    currentValues = registry[block.type]?.currentValues(flow, block).orEmpty(),
                    blockOptions = { type ->
                        flow.blocks.filter { type == null || it.type == type }.sortedBy { it.id }
                            .map { b -> b.id to (registry[b.type]?.summary(b) ?: b.type) }
                    },
                    onSave = {
                        if (it != block) {
                            actions.updateBlock(it)
                            confirm(context.getString(R.string.editor_edited, registry[block.type]?.displayName ?: block.type))
                        }
                        dialog = null
                    },
                    onDismiss = { dialog = null },
                )
            }
        }
        is EditorDialog.Menu -> {
            val block = flow.block(d.blockId)
            if (block == null) {
                dialog = null
            } else {
                BlockMenuDialog(
                    title = stringResource(R.string.menu_block_title, registry[block.type]?.displayName ?: block.type, block.id),
                    locked = state.locked,
                    onEdit = { dialog = EditorDialog.Edit(block.id) },
                    onDuplicate = { actions.duplicateBlock(block.id); dialog = null },
                    onDelete = {
                        actions.deleteBlock(block.id)
                        dialog = null
                        confirm(context.getString(R.string.editor_deleted_block, registry[block.type]?.displayName ?: block.type))
                    },
                    onDismiss = { dialog = null },
                )
            }
        }
        EditorDialog.GoTo -> GoToDialog(
            exists = { flow.block(it) != null },
            onGo = { id ->
                flow.block(id)?.let { b ->
                    viewport.centerOn(
                        Pt(b.x.toFloat() + FlowLayout.BLOCK_WIDTH / 2, b.y.toFloat() + FlowLayout.BLOCK_HEIGHT / 2),
                        density,
                    )
                    highlighted = id
                }
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        EditorDialog.Variables -> VariablesDialog(
            variables = state.variables,
            readOnly = state.locked,
            onRename = { from, to -> actions.renameVariable(from, to); dialog = null },
            onDismiss = { dialog = null },
        )
        EditorDialog.Properties -> PropertiesDialog(
            title = flow.title,
            description = flow.description,
            readOnly = state.locked,
            onSave = { t, desc -> actions.setProperties(t, desc); dialog = null },
            onDismiss = { dialog = null },
        )
    }
}
