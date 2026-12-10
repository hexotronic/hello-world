package app.flowpilot.editor

import androidx.compose.ui.graphics.Color
import app.flowpilot.editor.style.Neon
import app.flowpilot.engine.BlockCategory
import app.flowpilot.model.Port

/**
 * Port and category colours of the flowchart (own palette). Night colours are bright neon for the
 * dark background; day colours are darker so lines stay readable on white.
 */
object EditorColors {
    fun inPort(dark: Boolean): Color = port(Port.OK, dark)

    /** Runtime view: running fibers lime, waiting amber, paused by the debugger magenta. */
    fun activity(activity: FiberActivity): Color = when (activity) {
        FiberActivity.RUNNING -> Neon.Lime
        FiberActivity.WAITING -> Neon.Amber
        FiberActivity.PAUSED -> Neon.Magenta
    }

    fun port(port: Port, dark: Boolean = true): Color = if (dark) {
        when (port) {
            Port.OK, Port.GO -> Neon.Blue
            Port.YES -> Neon.Green
            Port.NO -> Neon.Red
            Port.FAIL -> Color(0xFFFF7A2F)
            Port.NEW -> Neon.Violet
            Port.DO -> Neon.Amber
            Port.NA -> Color(0xFF9AA4B8)
        }
    } else {
        when (port) {
            Port.OK, Port.GO -> Color(0xFF0277BD)
            Port.YES -> Color(0xFF00A05A)
            Port.NO -> Color(0xFFD81B4A)
            Port.FAIL -> Color(0xFFE65100)
            Port.NEW -> Color(0xFF7B3FE4)
            Port.DO -> Color(0xFFC77800)
            Port.NA -> Color(0xFF5F6B80)
        }
    }

    fun category(category: BlockCategory, dark: Boolean = true): Color = if (dark) {
        when (category) {
            BlockCategory.APPS -> Color(0xFF8C9BFF)
            BlockCategory.BATTERY_POWER -> Color(0xFF5CFF7A)
            BlockCategory.CAMERA_SOUND -> Color(0xFFFF4FA3)
            BlockCategory.CONCURRENCY -> Color(0xFFE0B98E)
            BlockCategory.CONNECTIVITY -> Color(0xFF3DA5FF)
            BlockCategory.CONTENT -> Color(0xFF1DE9B6)
            BlockCategory.DATE_TIME -> Color(0xFFFF7043)
            BlockCategory.FILE_STORAGE -> Color(0xFFD7B8A8)
            BlockCategory.FLOW -> Neon.Cyan
            BlockCategory.GENERAL -> Color(0xFF9FB3FF)
            BlockCategory.INTERFACE -> Color(0xFFE040FB)
            BlockCategory.LOCATION -> Neon.Lime
            BlockCategory.MESSAGING -> Color(0xFF40C4FF)
            BlockCategory.SENSOR -> Color(0xFFFFAB40)
            BlockCategory.SETTINGS -> Color(0xFFCFD8DC)
            BlockCategory.TELEPHONY -> Color(0xFF18FFFF)
        }
    } else {
        when (category) {
            BlockCategory.APPS -> Color(0xFF3F51B5)
            BlockCategory.BATTERY_POWER -> Color(0xFF2E7D32)
            BlockCategory.CAMERA_SOUND -> Color(0xFFC2185B)
            BlockCategory.CONCURRENCY -> Color(0xFF795548)
            BlockCategory.CONNECTIVITY -> Color(0xFF1565C0)
            BlockCategory.CONTENT -> Color(0xFF00796B)
            BlockCategory.DATE_TIME -> Color(0xFFE64A19)
            BlockCategory.FILE_STORAGE -> Color(0xFF6D4C41)
            BlockCategory.FLOW -> Color(0xFF00838F)
            BlockCategory.GENERAL -> Color(0xFF455A64)
            BlockCategory.INTERFACE -> Color(0xFF8E24AA)
            BlockCategory.LOCATION -> Color(0xFF558B2F)
            BlockCategory.MESSAGING -> Color(0xFF0277BD)
            BlockCategory.SENSOR -> Color(0xFFEF6C00)
            BlockCategory.SETTINGS -> Color(0xFF616161)
            BlockCategory.TELEPHONY -> Color(0xFF00838F)
        }
    }
}
