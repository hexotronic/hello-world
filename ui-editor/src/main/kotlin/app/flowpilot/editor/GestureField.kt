package app.flowpilot.editor

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.flowpilot.engine.GestureSegmenter
import app.flowpilot.engine.MotionGesture
import app.flowpilot.engine.ParamSpec
import app.flowpilot.model.ParamValue
import java.util.Locale

/**
 * "Record gesture" of Motion gesture: the button starts recording; the gesture ends after half a
 * second without motion and is stored as fixed text (decision E24).
 */
@Composable
internal fun GestureField(spec: ParamSpec, value: ParamValue.Fixed?, enabled: Boolean, onChange: (ParamValue?) -> Unit) {
    val context = LocalContext.current
    val preview = LocalInspectionMode.current
    val sensor = remember {
        if (preview) null else context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    }
    val gesture = MotionGesture.decode(value?.let(ParamValues::fixedText))
    var recording by remember { mutableStateOf(false) }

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
                gesture != null -> stringResource(R.string.gesture_recorded, String.format(Locale.ROOT, "%.1f", gesture.durationSeconds))
                else -> stringResource(R.string.gesture_none)
            }
            Text(
                status,
                style = MaterialTheme.typography.bodyMedium,
                color = if (recording) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (spec.help.isNotEmpty()) Text(spec.help, style = MaterialTheme.typography.bodySmall)
    }
}
