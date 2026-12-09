package app.flowpilot.ui.list

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flowpilot.R

@Composable
fun FlowListRoute(
    onOpenFlow: (String) -> Unit,
    onFlowCreated: (String) -> Unit,
    viewModel: FlowListViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    FlowListScreen(
        state = state,
        onQuery = viewModel::setQuery,
        onSort = viewModel::setSort,
        onOpenFlow = onOpenFlow,
        onCreate = { viewModel.create(onFlowCreated) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlowListScreen(
    state: FlowListState,
    onQuery: (String) -> Unit,
    onSort: (FlowSort) -> Unit,
    onOpenFlow: (String) -> Unit,
    onCreate: () -> Unit,
) {
    var searching by rememberSaveable { mutableStateOf(state.query.isNotEmpty()) }
    var sortOpen by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (searching) {
                        TextField(
                            value = state.query,
                            onValueChange = onQuery,
                            placeholder = { Text(stringResource(R.string.list_search)) },
                            singleLine = true,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                            ),
                        )
                    } else {
                        Text(stringResource(R.string.list_title))
                    }
                },
                actions = {
                    if (searching) {
                        IconButton(onClick = { searching = false; onQuery("") }) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.list_close_search))
                        }
                    } else {
                        IconButton(onClick = { searching = true }) {
                            Icon(Icons.Default.Search, contentDescription = stringResource(R.string.list_search))
                        }
                    }
                    Box {
                        IconButton(onClick = { sortOpen = true }) {
                            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = stringResource(R.string.list_sort))
                        }
                        DropdownMenu(expanded = sortOpen, onDismissRequest = { sortOpen = false }) {
                            for ((sort, label) in listOf(
                                FlowSort.TITLE to R.string.list_sort_title,
                                FlowSort.MODIFIED to R.string.list_sort_modified,
                                FlowSort.CREATED to R.string.list_sort_created,
                            )) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(label)) },
                                    leadingIcon = { RadioButton(selected = state.sort == sort, onClick = null) },
                                    onClick = { sortOpen = false; onSort(sort) },
                                )
                            }
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onCreate) {
                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.list_new_flow))
            }
        },
    ) { padding ->
        when {
            state.loading -> Unit
            state.items.isEmpty() -> Box(
                Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (state.totalCount == 0) stringResource(R.string.list_empty)
                    else stringResource(R.string.list_no_match, state.query),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> LazyColumn(contentPadding = PaddingValues(bottom = 88.dp), modifier = Modifier.padding(padding)) {
                items(state.items, key = { it.summary.id }) { item ->
                    FlowRow(item) { onOpenFlow(item.summary.id) }
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun FlowRow(item: FlowListItem, onClick: () -> Unit) {
    val running = item.runningFibers > 0
    ListItem(
        headlineContent = { Text(item.summary.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = when {
            running -> ({ Text(stringResource(R.string.list_running, item.runningFibers), color = MaterialTheme.colorScheme.primary) })
            item.summary.description.isNotBlank() -> ({
                Text(item.summary.description, maxLines = 2, overflow = TextOverflow.Ellipsis)
            })
            else -> null
        },
        leadingContent = {
            Icon(
                if (running) Icons.Default.PlayCircle else Icons.Outlined.AccountTree,
                contentDescription = null,
                tint = if (running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}
