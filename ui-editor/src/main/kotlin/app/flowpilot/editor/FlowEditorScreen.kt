package app.flowpilot.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.SelectAll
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
import androidx.compose.runtime.DisposableEffect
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
    fun deleteBlocks(ids: Set<Int>)

    /** Pastes copied blocks with new numbers, top-left corner at (x, y); returns the new numbers. */
    fun pasteBlocks(blocks: List<Block>, x: Double, y: Double): List<Int>
    fun renameVariable(from: String, to: String)
    fun setProperties(title: String, description: String)
    fun setLocked(locked: Boolean)

    /** The view when the editor closes: zoom and the flowchart point (dp) at the center. */
    fun saveView(zoom: Double, centerX: Double, centerY: Double) {}
}

/** Which dialog the editor currently shows. */
private sealed interface EditorDialog {
    data object Picker : EditorDialog
    data class Edit(val blockId: Int) : EditorDialog
    data object ByPrivilege : EditorDialog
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
    DisposableEffect(viewport) {
        onDispose {
            if (viewport.initialized) {
                val center = viewport.center(density)
                actions.saveView(viewport.scale.toDouble(), center.x.toDouble(), center.y.toDouble())
            }
        }
    }
    var dialog by remember { mutableStateOf<EditorDialog?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var selectMenuOpen by remember { mutableStateOf(false) }
    var selectionMenuOpen by remember { mutableStateOf(false) }
    /** Selection mode (Automate video V10): the selected block numbers; empty = normal mode. */
    var selectionState by remember { mutableStateOf(emptySet<Int>()) }
    /** A block just added, until the view shows it. */
    var added by remember { mutableStateOf<Int?>(null) }
    var highlighted by remember { mutableStateOf<Int?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val flow = state.flow
    // blocks removed by undo or delete drop out of the selection
    val selection = selectionState.filterTo(linkedSetOf()) { flow.block(it) != null }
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

    /** A plain message without UNDO. */
    fun notify(message: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(message, duration = SnackbarDuration.Short)
        }
    }

    fun plural(id: Int, n: Int) = context.resources.getQuantityString(id, n, n)

    /** Pastes [blocks] with their top-left corner at ([x], [y]) and selects the new blocks. */
    fun paste(blocks: List<Block>, x: Double, y: Double, message: Int) {
        val ids = actions.pasteBlocks(blocks, x, y)
        if (ids.isNotEmpty()) {
            selectionState = ids.toSet()
            confirm(plural(message, ids.size))
        }
    }

    // a new block gets a free place, which can be outside the view
    LaunchedEffect(added, flow) {
        val block = added?.let(flow::block) ?: return@LaunchedEffect
        viewport.reveal(Pt(block.x.toFloat() + FlowLayout.BLOCK_WIDTH / 2, block.y.toFloat() + FlowLayout.BLOCK_HEIGHT / 2), density)
        added = null
    }

    BackHandler(enabled = selection.isNotEmpty()) { selectionState = emptySet() }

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
                if (selection.isNotEmpty()) {
                    // selection mode: "← 1 block", select, copy and more (Automate video V10)
                    TopAppBar(
                        title = { Text(plural(R.plurals.selection_count, selection.size), maxLines = 1) },
                        navigationIcon = {
                            IconButton(onClick = { selectionState = emptySet() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.selection_clear))
                            }
                        },
                        actions = {
                            Box {
                                IconButton(onClick = { selectMenuOpen = true }) {
                                    Icon(Icons.Default.SelectAll, contentDescription = stringResource(R.string.selection_select))
                                }
                                DropdownMenu(expanded = selectMenuOpen, onDismissRequest = { selectMenuOpen = false }) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.selection_all)) },
                                        onClick = {
                                            selectMenuOpen = false
                                            selectionState = flow.blocks.map { it.id }.toSet()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.selection_by_privilege)) },
                                        onClick = { selectMenuOpen = false; dialog = EditorDialog.ByPrivilege },
                                    )
                                }
                            }
                            IconButton(onClick = {
                                val copied = FlowEdits.copyBlocks(flow, selection)
                                BlockClipboard.blocks = copied
                                selectionState = emptySet()
                                notify(plural(R.plurals.selection_copied, copied.size))
                            }) {
                                Icon(Icons.Default.ContentCopy, contentDescription = stringResource(R.string.selection_copy))
                            }
                            Box {
                                IconButton(onClick = { selectionMenuOpen = true }) {
                                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.editor_more))
                                }
                                DropdownMenu(expanded = selectionMenuOpen, onDismissRequest = { selectionMenuOpen = false }) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.selection_duplicate)) },
                                        enabled = !state.locked,
                                        onClick = {
                                            selectionMenuOpen = false
                                            val copied = FlowEdits.copyBlocks(flow, selection)
                                            // next to the originals, like Duplicate of a single block
                                            paste(copied, copied.minOf { it.x } + 24, copied.minOf { it.y } + 96, R.plurals.selection_duplicated)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.selection_delete)) },
                                        enabled = !state.locked,
                                        onClick = {
                                            selectionMenuOpen = false
                                            val n = selection.size
                                            actions.deleteBlocks(selection)
                                            selectionState = emptySet()
                                            confirm(plural(R.plurals.selection_deleted, n))
                                        },
                                    )
                                }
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
                                    text = { Text(stringResource(R.string.editor_paste)) },
                                    enabled = BlockClipboard.blocks.isNotEmpty() && !state.locked,
                                    onClick = {
                                        menuOpen = false
                                        val blocks = BlockClipboard.blocks
                                        val width = blocks.maxOf { it.x } - blocks.minOf { it.x } + FlowLayout.BLOCK_WIDTH
                                        val height = blocks.maxOf { it.y } - blocks.minOf { it.y } + FlowLayout.BLOCK_HEIGHT
                                        val center = viewport.center(density)
                                        paste(blocks, center.x - width / 2, center.y - height / 2, R.plurals.selection_pasted)
                                    },
                                )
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
            if (!state.locked && selection.isEmpty()) {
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
            selection = selection,
            onBlockClick = { id ->
                // in selection mode a tap adds or removes the block
                when {
                    selection.isEmpty() -> dialog = EditorDialog.Edit(id)
                    id in selection -> selectionState = selection - id
                    else -> selectionState = selection + id
                }
            },
            onBlockLongClick = { id -> selectionState = selection + id },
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
            onBlockDrag = { id ->
                // dragging a block ends the selection mode (video V10)
                if (id != null) selectionState = emptySet()
                dragging = id?.let { context.getString(R.string.editor_block_drag, blockName(it)) }
            },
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
                added = id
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
        EditorDialog.ByPrivilege -> SelectByPrivilegeDialog(
            privileges = BlockSelection.privileges(flow, registry),
            initiallyChecked = BlockSelection.privilegesOf(flow, registry, selection),
            onSelect = { names ->
                selectionState = BlockSelection.blocksUsing(flow, registry, names)
                dialog = null
            },
            onDismiss = { dialog = null },
        )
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
