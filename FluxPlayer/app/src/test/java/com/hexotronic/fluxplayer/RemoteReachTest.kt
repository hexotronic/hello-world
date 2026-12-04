package com.hexotronic.fluxplayer

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.hexotronic.fluxplayer.data.Prefs
import com.hexotronic.fluxplayer.lan.FluxLinkService
import com.hexotronic.fluxplayer.lan.FluxServer
import com.hexotronic.fluxplayer.lan.ScreenShare
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** PC → Handy: Anfrage, die am Handy nicht ankommen kann, und „Im Hintergrund erreichbar“. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RemoteReachTest {

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Test
    fun anfrageOhneZustellwegWirdSofortAbgelehnt() {
        val before = ScreenShare.canAskUser
        ScreenShare.canAskUser = { false }
        try {
            val t0 = System.currentTimeMillis()
            val e = runCatching { ScreenShare.request(app, "PC") }.exceptionOrNull()
            assertTrue(e is FluxServer.RemoteRefused)
            assertEquals(409, (e as FluxServer.RemoteRefused).status)
            assertTrue(e.message.orEmpty().contains("Im Hintergrund erreichbar"))
            // nicht erst nach 60 s
            assertTrue(System.currentTimeMillis() - t0 < 2000)
        } finally {
            ScreenShare.canAskUser = before
        }
    }

    @Test
    fun hintergrundDienstFolgtDerEinstellung() {
        val p = Prefs(app)
        p.lanEnabled = true
        p.lanBackground = true
        FluxLinkService.sync(app)
        val started = shadowOf(app).nextStartedService
        assertNotNull(started)
        assertEquals(FluxLinkService::class.java.name, started.component?.className)

        p.lanBackground = false
        FluxLinkService.sync(app)
        assertEquals(FluxLinkService::class.java.name, shadowOf(app).nextStoppedService?.component?.className)
    }

    @Test
    fun hintergrundDienstLaeuftImVordergrundUndLaesstSichAusschalten() {
        val p = Prefs(app)
        p.lanEnabled = true
        p.lanBackground = true
        val c = Robolectric.buildService(FluxLinkService::class.java).create()
        c.startCommand(0, 1)
        val n = shadowOf(c.get()).lastForegroundNotification
        assertNotNull(n)
        assertEquals("FluxLink bereit", n.extras.getCharSequence("android.title").toString())
        assertTrue(n.actions.any { it.title.toString() == "Ausschalten" })

        c.withIntent(Intent(app, FluxLinkService::class.java).setAction(FluxLinkService.ACTION_STOP)).startCommand(0, 2)
        assertFalse(Prefs(app).lanBackground)
        assertTrue(shadowOf(c.get()).isStoppedBySelf)
    }
}
