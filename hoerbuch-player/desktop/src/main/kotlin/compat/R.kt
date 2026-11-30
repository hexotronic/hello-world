package io.github.hexotronic.lauscher

/** The few Android resources the shared UI refers to: the two fonts (copied from app/src/main/res/font). */
object R {
    object font {
        const val silkscreen_regular = 1
        const val silkscreen_bold = 2
        const val space_mono_regular = 3
        const val space_mono_bold = 4
    }

    fun fontPath(id: Int): String = when (id) {
        font.silkscreen_regular -> "font/silkscreen_regular.ttf"
        font.silkscreen_bold -> "font/silkscreen_bold.ttf"
        font.space_mono_regular -> "font/space_mono_regular.ttf"
        else -> "font/space_mono_bold.ttf"
    }
}
