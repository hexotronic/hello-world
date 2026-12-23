package app.flowpilot.editor

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.flowpilot.engine.GestureMatcher
import app.flowpilot.engine.GestureSegmenter
import app.flowpilot.engine.MotionGesture
import app.flowpilot.model.ParamValue
import java.util.Locale

/**
 * "Record gesture" of Motion gesture: the button starts recording; the gesture ends after half a
 * second without motion and is stored as fixed text (decision E24). "Test" stays on while the block
 * is open and shows how well each performed gesture fits, compared exactly as the block does it;
 * − and + set the [accuracy] it needs.
 */
@Composable
internal fun GestureField(
    value: ParamValue.Fixed?,
    accuracy: ParamValue?,
    movementsChosen: Boolean,
    enabled: Boolean,
    onAccuracy: (Int) -> Unit,
    onChange: (ParamValue?) -> Unit,
) {
    val context = LocalContext.current
    val preview = LocalInspectionMode.current
    val sensor = remember {
        if (preview) null else context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    }
    val text = value?.let(ParamValues::fixedText)
    val gesture = remember(text) { MotionGesture.decode(text) }
    var recording by remember { mutableStateOf(false) }
    var testing by rememberSaveable { mutableStateOf(false) }

    if (recording && sensor != null) {
        DisposableEffect(sensor) {
            val manager = context.getSystemService(SensorManager::class.java)
            val segmenter = GestureSegmenter()
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    val done = segmenter.add(event.values) ?: return
                    recording = false
                    onChange(ParamValue.Fixed.text(MotionGesture(done).encode()))
                }

                override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
            }
            manager.registerListener(listener, sensor, MotionGesture.PERIOD_MICROS)
            onDispose { manager.unregisterListener(listener) }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = { recording = !recording },
                enabled = enabled && (sensor != null || preview),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)),
            ) {
                Icon(
                    if (recording) Icons.Default.Stop else Icons.Default.FiberManualRecord,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary,
                )
                Text(
                    stringResource(if (recording) R.string.gesture_stop else R.string.gesture_record),
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            val status = when {
                sensor == null && !preview -> stringResource(R.string.gesture_no_sensor)
                recording -> stringResource(R.string.gesture_waiting)
                gesture != null -> stringResource(R.string.gesture_recorded, seconds(gesture.durationSeconds))
                else -> stringResource(R.string.gesture_none)
            }
            Text(
                status,
                style = MaterialTheme.typography.bodyMedium,
                color = if (recording) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (gesture != null) {
            GestureTest(
                gesture, sensor, accuracy, movementsChosen, enabled,
                // while recording, the movement belongs to the new gesture
                on = testing, paused = recording, canTest = sensor != null || preview,
                onSwitch = { testing = it }, onAccuracy = onAccuracy,
            )
        }
    }
}

/** Highest accuracy + offers: nobody repeats a movement exactly, so 100 % would never be reached. */
private const val MAX_STEP = 95

/** One performed gesture of the test. */
internal data class GestureAttempt(val accuracy: Int, val seconds: Double)

@Composable
private fun GestureTest(
    gesture: MotionGesture,
    sensor: Sensor?,
    accuracy: ParamValue?,
    movementsChosen: Boolean,
    enabled: Boolean,
    on: Boolean,
    paused: Boolean,
    canTest: Boolean,
    onSwitch: (Boolean) -> Unit,
    onAccuracy: (Int) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    // the number typed in the Accuracy field; what isn't usable there tests with the default
    val needed = (accuracy as? ParamValue.Fixed)?.let(ParamValues::fixedText)?.trim()?.toDoubleOrNull()?.toInt()
        ?.takeIf { it in 1..100 } ?: GestureMatcher.DEFAULT_ACCURACY
    val currentNeeded by rememberUpdatedState(needed)
    // attempts keep only their accuracy, so changing the needed one judges them anew
    val attempts = remember(gesture) { mutableStateListOf<GestureAttempt>() }

    if (on && !paused && sensor != null) {
        DisposableEffect(sensor, gesture) {
            val manager = context.getSystemService(SensorManager::class.java)
            val segmenter = GestureSegmenter()
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    val done = segmenter.add(event.values) ?: return
                    val result = GestureAttempt(GestureMatcher.accuracy(gesture, done), MotionGesture(done).durationSeconds)
                    attempts += result
                    // felt without looking: the screen is hard to read while shaking the device
                    if (result.accuracy >= currentNeeded) view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                }

                override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
            }
            manager.registerListener(listener, sensor, MotionGesture.PERIOD_MICROS)
            onDispose { manager.unregisterListener(listener) }
        }
        DisposableEffect(view) {
            val before = view.keepScreenOn
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = before }
        }
    }

    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        val label = stringResource(R.string.gesture_test)
        Switch(checked = on, onCheckedChange = onSwitch, enabled = canTest, modifier = Modifier.semantics { contentDescription = label })
        Text(stringResource(R.string.gesture_test), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        if (accuracy !is ParamValue.Expr) {
            // in steps of 5, also from a number in between that was typed
            IconButton(onClick = { onAccuracy(((needed - 1) / 5 * 5).coerceAtLeast(5)) }, enabled = enabled && needed > 5) {
                Icon(Icons.Default.Remove, contentDescription = stringResource(R.string.gesture_accuracy_less))
            }
            Text(stringResource(R.string.gesture_accuracy, needed), style = MaterialTheme.typography.bodyMedium)
            IconButton(onClick = { onAccuracy((needed / 5 * 5 + 5).coerceAtMost(MAX_STEP)) }, enabled = enabled && needed < MAX_STEP) {
                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.gesture_accuracy_more))
            }
        }
    }
    if (accuracy is ParamValue.Expr) {
        Text(stringResource(R.string.gesture_accuracy_expression, needed), style = MaterialTheme.typography.bodySmall, color = muted)
    }
    if (!on) return
    val last = attempts.lastOrNull()
    if (last == null) {
        Text(stringResource(R.string.gesture_test_waiting), style = MaterialTheme.typography.bodyMedium, color = muted)
    } else {
        val hit = last.accuracy >= needed
        val color = if (hit) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
        Text(
            stringResource(if (hit) R.string.gesture_test_hit else R.string.gesture_test_miss, last.accuracy),
            style = MaterialTheme.typography.titleLarge,
            color = color,
        )
        LinearProgressIndicator(progress = { last.accuracy / 100f }, color = color, modifier = Modifier.fillMaxWidth())
        if (last.seconds > 2 * gesture.durationSeconds || last.seconds < gesture.durationSeconds / 2) {
            Text(
                stringResource(R.string.gesture_test_length, seconds(last.seconds), seconds(gesture.durationSeconds)),
                style = MaterialTheme.typography.bodySmall,
                color = muted,
            )
        }
        Text(
            stringResource(
                R.string.gesture_test_count, attempts.count { it.accuracy >= needed }, attempts.size,
                attempts.takeLast(5).joinToString(", ") { "${it.accuracy} %" },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = muted,
        )
    }
    if (movementsChosen) {
        Text(stringResource(R.string.gesture_test_movements), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}

private fun seconds(value: Double) = String.format(Locale.ROOT, "%.1f", value)
