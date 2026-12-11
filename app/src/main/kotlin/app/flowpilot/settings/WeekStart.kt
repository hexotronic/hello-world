package app.flowpilot.settings

import java.time.DayOfWeek
import java.time.temporal.WeekFields
import java.util.Locale

/**
 * Settings → First day of week. Date dialogs take the first day from their locale, so the user's
 * language gets a week start of its own: first through the Unicode "fw" keyword, and where the
 * runtime ignores it through a region that starts the week on that day (CLDR week data).
 */
object WeekStart {
    /** Choices offered in the settings; null = from the device language. */
    val CHOICES: List<DayOfWeek?> = listOf(null, DayOfWeek.MONDAY, DayOfWeek.SUNDAY, DayOfWeek.SATURDAY)

    private val REGION = mapOf(
        DayOfWeek.MONDAY to "DE",
        DayOfWeek.SUNDAY to "US",
        DayOfWeek.SATURDAY to "EG",
    )

    fun locale(base: Locale, day: DayOfWeek): Locale {
        if (WeekFields.of(base).firstDayOfWeek == day) return base
        val keyword = runCatching {
            Locale.Builder().setLocale(base).setUnicodeLocaleKeyword("fw", day.name.take(3).lowercase(Locale.ROOT)).build()
        }.getOrNull()
        if (keyword != null && WeekFields.of(keyword).firstDayOfWeek == day) return keyword
        val region = REGION[day] ?: return base
        val regional = Locale.Builder().setLanguage(base.language).setRegion(region).build()
        return if (WeekFields.of(regional).firstDayOfWeek == day) regional else base
    }
}
