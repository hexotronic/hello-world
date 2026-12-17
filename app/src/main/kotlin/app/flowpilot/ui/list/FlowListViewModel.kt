package app.flowpilot.ui.list

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.flowpilot.data.FlowRepository
import app.flowpilot.data.FlowSummary
import app.flowpilot.data.FlowTransfer
import app.flowpilot.data.TransferResult
import app.flowpilot.engine.FlowEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class FlowSort { TITLE, MODIFIED, CREATED }

data class FlowListItem(val summary: FlowSummary, val runningFibers: Int)

data class FlowListState(
    val loading: Boolean = true,
    val items: List<FlowListItem> = emptyList(),
    val totalCount: Int = 0,
    val query: String = "",
    val sort: FlowSort = FlowSort.TITLE,
)

/** Filters and sorts flow summaries; pure so it can be unit tested. */
fun arrangeFlows(
    flows: List<FlowSummary>,
    running: Map<String, Int>,
    query: String,
    sort: FlowSort,
): List<FlowListItem> {
    val q = query.trim()
    val filtered = if (q.isEmpty()) {
        flows
    } else {
        flows.filter { it.title.contains(q, ignoreCase = true) || it.description.contains(q, ignoreCase = true) }
    }
    val sorted = when (sort) {
        FlowSort.TITLE -> filtered.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it: FlowSummary -> it.title })
        FlowSort.MODIFIED -> filtered.sortedByDescending { it.modifiedAt }
        FlowSort.CREATED -> filtered.sortedByDescending { it.createdAt }
    }
    return sorted.map { FlowListItem(it, running[it.id] ?: 0) }
}

@HiltViewModel
class FlowListViewModel @Inject constructor(
    private val repository: FlowRepository,
    engine: FlowEngine,
    private val savedState: SavedStateHandle,
    private val transfer: FlowTransfer,
    private val registry: app.flowpilot.engine.BlockRegistry,
) : ViewModel() {
    private val query = savedState.getStateFlow(KEY_QUERY, "")
    private val sort = savedState.getStateFlow(KEY_SORT, FlowSort.TITLE.name)

    val state: StateFlow<FlowListState> = combine(
        repository.observeSummaries(),
        engine.running,
        query,
        sort,
    ) { flows, running, q, s ->
        val order = FlowSort.valueOf(s)
        FlowListState(
            loading = false,
            items = arrangeFlows(flows, running, q, order),
            totalCount = flows.size,
            query = q,
            sort = order,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FlowListState())

    fun setQuery(q: String) {
        savedState[KEY_QUERY] = q
    }

    fun setSort(s: FlowSort) {
        savedState[KEY_SORT] = s.name
    }

    fun create(onCreated: (String) -> Unit) {
        viewModelScope.launch { onCreated(repository.create().id) }
    }

    /** Imports a flow file or the flows of a backup (Import flow in the ⋮ menu). */
    suspend fun import(text: String): TransferResult = transfer.import(text)

    /** The prompt for building a flow in an AI chat: format and catalog of all blocks. */
    fun aiPrompt(): String = app.flowpilot.engine.ClaudeFlows.prompt(registry)

    /** Adds a flow pasted from an AI chat; the problems FlowPilot found in it (unknown blocks …). */
    suspend fun paste(text: String): Pair<TransferResult, List<String>> {
        val result = transfer.import(app.flowpilot.engine.ClaudeFlows.normalize(text))
        val issues = result.flows.flatMap { app.flowpilot.engine.ClaudeFlows.check(it, registry) }
        return result to issues
    }

    private companion object {
        const val KEY_QUERY = "query"
        const val KEY_SORT = "sort"
    }
}
