package app.flowpilot.blocks

import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** App start voice and the App shortcut blocks (RESEARCH §50). */
@OptIn(ExperimentalCoroutinesApi::class)
class ShortcutBlocksTest {
    private val fakes = Fakes()

    @Test
    fun `app start voice adds the voice category`() = runTest {
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 2), block(2, "apps.app_start_voice", params = mapOf(
            "action" to fixed("android.intent.action.VOICE_COMMAND"), "category" to fixed("android.intent.category.DEFAULT"),
        ))))
        advanceUntilIdle()
        assertEquals(
            listOf("activity android.intent.action.VOICE_COMMAND android.intent.category.DEFAULT,android.intent.category.VOICE"),
            fakes.apps.started,
        )
    }

    @Test
    fun `shortcuts are installed, updated and started`() = runTest {
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "apps.app_shortcut_install", Port.YES to 3, Port.NO to 9, params = mapOf(
                "label" to fixed("Mail"), "package" to fixed("com.example.mail"),
            ), outputs = mapOf("id" to "id")),
            block(3, "apps.app_shortcut_update", Port.YES to 4, Port.NO to 9, params = mapOf(
                "id" to expr("id"), "label" to fixed("Inbox"), "package" to fixed("com.example.mail"),
            )),
            block(4, "apps.app_shortcut_update", Port.YES to 9, Port.NO to 5, params = mapOf(
                "id" to fixed("other"), "package" to fixed("com.example.mail"),
            )),
            block(5, "apps.app_shortcut_start", Port.OK to 6, params = mapOf("shortcut" to expr("id"))),
            log(6, "{id}"),
            log(9, "unexpected"),
        ))
        advanceUntilIdle()
        assertEquals(listOf("id-1"), engine.appended())
        assertEquals(
            listOf("pin Mail null com.example.mail null", "update id-1 Inbox", "update other null", "start id-1"),
            fakes.apps.shortcuts,
        )
    }

    @Test
    fun `install takes the NO path when the launcher can't pin`() = runTest {
        fakes.apps.pinSupported = false
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "apps.app_shortcut_install", Port.YES to 3, Port.NO to 4, params = mapOf("package" to fixed("a.b"))),
            log(3, "yes"),
            log(4, "no"),
        ))
        advanceUntilIdle()
        assertEquals(listOf("no"), engine.appended())
    }
}
