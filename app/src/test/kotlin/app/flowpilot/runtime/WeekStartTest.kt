package app.flowpilot.runtime

import app.flowpilot.settings.WeekStart
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.DayOfWeek
import java.time.temporal.WeekFields
import java.util.Locale

/** Settings → First day of week: the locale handed to the date dialog starts the week on the chosen day. */
class WeekStartTest {
    @Test
    fun `every choice gives a locale with that first day and the same language`() {
        for (base in listOf(Locale.US, Locale.GERMANY, Locale.forLanguageTag("ar-EG"))) {
            for (day in WeekStart.CHOICES.filterNotNull()) {
                val locale = WeekStart.locale(base, day)
                assertEquals(day, WeekFields.of(locale).firstDayOfWeek, "$base → $day")
                assertEquals(base.language, locale.language)
            }
        }
    }
}
