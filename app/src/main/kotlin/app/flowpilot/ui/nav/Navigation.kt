package app.flowpilot.ui.nav

import androidx.compose.runtime.Composable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import app.flowpilot.ui.detail.FlowDetailRoute
import app.flowpilot.ui.detail.FlowDetailViewModel
import app.flowpilot.ui.editor.FlowEditorRoute
import app.flowpilot.ui.editor.FlowEditorViewModel
import app.flowpilot.ui.list.FlowListRoute
import app.flowpilot.ui.runtime.FlowRuntimeRoute
import app.flowpilot.ui.runtime.FlowRuntimeViewModel
import app.flowpilot.ui.settings.SettingsRoute
import app.flowpilot.ui.settings.SettingsViewModel
import app.flowpilot.engine.BlockRegistry
import kotlinx.serialization.Serializable

@Serializable
data object FlowListKey : NavKey

@Serializable
data class FlowDetailKey(val flowId: String) : NavKey

@Serializable
data class FlowEditorKey(val flowId: String) : NavKey

@Serializable
data class FlowRuntimeKey(val flowId: String) : NavKey

@Serializable
data object SettingsKey : NavKey

@Serializable
data object AssistantKey : NavKey

/** Choosing the assistant's AI model. */
@Serializable
data object ModelsKey : NavKey

/** Back stack and screens (Navigation 3). Every entry gets its own ViewModel store. */
@Composable
fun FlowPilotNavigation(registry: BlockRegistry, alwaysEditFlowchart: () -> Boolean = { false }) {
    val backStack = rememberNavBackStack(FlowListKey)
    NavDisplay(
        backStack = backStack,
        onBack = { backStack.removeLastOrNull() },
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
        ),
        entryProvider = entryProvider {
            entry<FlowListKey> {
                FlowListRoute(
                    onOpenFlow = { id ->
                        // Settings → Always edit flowchart: details stay below, so Back leads there.
                        backStack.add(FlowDetailKey(id))
                        if (alwaysEditFlowchart()) backStack.add(FlowEditorKey(id))
                    },
                    onFlowCreated = { id ->
                        backStack.add(FlowDetailKey(id))
                        backStack.add(FlowEditorKey(id))
                    },
                    onOpenSettings = { backStack.add(SettingsKey) },
                    onOpenAssistant = { backStack.add(AssistantKey) },
                )
            }
            entry<FlowDetailKey> { key ->
                val vm = hiltViewModel<FlowDetailViewModel, FlowDetailViewModel.Factory>(
                    creationCallback = { it.create(key.flowId) },
                )
                FlowDetailRoute(
                    viewModel = vm,
                    onBack = { backStack.removeLastOrNull() },
                    onEditFlowchart = { backStack.add(FlowEditorKey(key.flowId)) },
                    onOpenFlow = { backStack.add(FlowDetailKey(it)) },
                    onOpenRuntime = { backStack.add(FlowRuntimeKey(key.flowId)) },
                )
            }
            entry<FlowEditorKey> { key ->
                val vm = hiltViewModel<FlowEditorViewModel, FlowEditorViewModel.Factory>(
                    creationCallback = { it.create(key.flowId) },
                )
                FlowEditorRoute(viewModel = vm, onBack = { backStack.removeLastOrNull() })
            }
            entry<FlowRuntimeKey> { key ->
                val vm = hiltViewModel<FlowRuntimeViewModel, FlowRuntimeViewModel.Factory>(
                    creationCallback = { it.create(key.flowId) },
                )
                FlowRuntimeRoute(viewModel = vm, registry = registry, onBack = { backStack.removeLastOrNull() })
            }
            entry<AssistantKey> {
                app.flowpilot.ui.assistant.AssistantRoute(
                    viewModel = hiltViewModel<app.flowpilot.ui.assistant.AssistantViewModel>(),
                    onBack = { backStack.removeLastOrNull() },
                    onModels = { backStack.add(ModelsKey) },
                )
            }
            entry<ModelsKey> {
                app.flowpilot.ui.assistant.ModelsRoute(
                    viewModel = hiltViewModel<app.flowpilot.ui.assistant.ModelsViewModel>(),
                    onBack = { backStack.removeLastOrNull() },
                )
            }
            entry<SettingsKey> {
                SettingsRoute(viewModel = hiltViewModel<SettingsViewModel>(), onBack = { backStack.removeLastOrNull() })
            }
        },
    )
}
