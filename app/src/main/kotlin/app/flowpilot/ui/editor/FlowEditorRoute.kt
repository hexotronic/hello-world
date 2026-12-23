package app.flowpilot.ui.editor

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flowpilot.R
import app.flowpilot.editor.FlowEditorScreen

@Composable
fun FlowEditorRoute(viewModel: FlowEditorViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.stopped.collect { Toast.makeText(context, R.string.editor_flow_stopped, Toast.LENGTH_LONG).show() }
    }
    when (val s = state) {
        is EditorScreenState.Ready -> FlowEditorScreen(
            state = s.editor,
            registry = viewModel.registry,
            actions = viewModel,
            onBack = onBack,
        )
        else -> Surface(Modifier.fillMaxSize()) {
            Box(Modifier.safeDrawingPadding().padding(16.dp)) {
                Text(
                    when (s) {
                        EditorScreenState.Loading -> stringResource(R.string.loading)
                        EditorScreenState.Missing -> stringResource(R.string.not_found)
                        is EditorScreenState.Broken -> stringResource(R.string.detail_broken, s.message)
                        is EditorScreenState.Ready -> ""
                    },
                    color = if (s is EditorScreenState.Broken) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}
