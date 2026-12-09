package app.flowpilot.editor

import androidx.compose.ui.graphics.Color
import app.flowpilot.engine.BlockCategory
import app.flowpilot.model.Port

/** Port and category colours of the flowchart (own palette). */
object EditorColors {
    val inPort = Color(0xFF3D7BE0)

    fun port(port: Port): Color = when (port) {
        Port.OK, Port.GO -> Color(0xFF3D7BE0)
        Port.YES -> Color(0xFF2E9E5B)
        Port.NO -> Color(0xFFD9493F)
        Port.FAIL -> Color(0xFFE0663A)
        Port.NEW -> Color(0xFF8E57D6)
        Port.DO -> Color(0xFFE8962E)
    }

    fun category(category: BlockCategory): Color = when (category) {
        BlockCategory.APPS -> Color(0xFF5C6BC0)
        BlockCategory.BATTERY_POWER -> Color(0xFF43A047)
        BlockCategory.CAMERA_SOUND -> Color(0xFFD81B60)
        BlockCategory.CONCURRENCY -> Color(0xFF8D6E63)
        BlockCategory.CONNECTIVITY -> Color(0xFF1E88E5)
        BlockCategory.CONTENT -> Color(0xFF00897B)
        BlockCategory.DATE_TIME -> Color(0xFFF4511E)
        BlockCategory.FILE_STORAGE -> Color(0xFF6D4C41)
        BlockCategory.FLOW -> Color(0xFF3949AB)
        BlockCategory.GENERAL -> Color(0xFF546E7A)
        BlockCategory.INTERFACE -> Color(0xFF8E24AA)
        BlockCategory.LOCATION -> Color(0xFF7CB342)
        BlockCategory.MESSAGING -> Color(0xFF039BE5)
        BlockCategory.SENSOR -> Color(0xFFFB8C00)
        BlockCategory.SETTINGS -> Color(0xFF757575)
        BlockCategory.TELEPHONY -> Color(0xFF00ACC1)
    }
}
