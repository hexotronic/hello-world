package com.hexotronic.fluxplayer

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.hexotronic.fluxplayer.data.Prefs
import com.hexotronic.fluxplayer.net.VpnMonitor
import com.hexotronic.fluxplayer.net.WebGuard
import com.hexotronic.fluxplayer.player.PlaybackService
import com.hexotronic.fluxplayer.player.PlayerHolder
import com.hexotronic.fluxplayer.ui.home.VpnChip
import com.hexotronic.fluxplayer.ui.home.VpnSettingsContent
import com.hexotronic.fluxplayer.ui.home.VpnUiState
import com.hexotronic.fluxplayer.ui.theme.FluxTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/** VPN-Status und „Web-Videos nur mit VPN“ (Android) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VpnTest {
    @get:Rule
    val rule = createComposeRule()

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val cm: ConnectivityManager get() = ctx.getSystemService(ConnectivityManager::class.java)
    private var netId = 500

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        VpnUiState.badge = null
        VpnUiState.onlyWeb = null
    }

    private fun idle(ms: Long = 300) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
            Thread.sleep(10)
        }
    }

    /** VPN-Netz („tun0“ mit Adresse) anmelden und den Rückruf auslösen, wie Android es tut */
    private fun connectVpn(address: String, iface: String = "tun0"): Network {
        val n = ShadowNetwork.newInstance(netId++)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        @Suppress("DEPRECATION")
        shadowOf(cm).addNetwork(n, org.robolectric.shadows.ShadowNetworkInfo.newInstance(android.net.NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_VPN, 0, true, android.net.NetworkInfo.State.CONNECTED))
        shadowOf(cm).setNetworkCapabilities(n, caps)
        val lp = LinkProperties()
        ReflectionHelpers.callInstanceMethod<Any>(lp, "setInterfaceName", ClassParameter.from(String::class.java, iface))
        val la = ReflectionHelpers.callConstructor(LinkAddress::class.java, ClassParameter.from(InetAddress::class.java, InetAddress.getByName(address)), ClassParameter.from(Int::class.javaPrimitiveType, 32))
        ReflectionHelpers.callInstanceMethod<Any>(lp, "addLinkAddress", ClassParameter.from(LinkAddress::class.java, la))
        shadowOf(cm).setLinkProperties(n, lp)
        shadowOf(cm).networkCallbacks.forEach { it.onAvailable(n); it.onLinkPropertiesChanged(n, lp) }
        idle(100)
        return n
    }

    private fun disconnectVpn(n: Network) {
        shadowOf(cm).removeNetwork(n)
        shadowOf(cm).setNetworkCapabilities(n, null)
        shadowOf(cm).networkCallbacks.forEach { it.onLost(n) }
        idle(100)
    }

    @Test
    fun webAdressenWieAmPc() {
        val f = listOf(File("../desktop/test/fixtures/web-urls.json"), File("desktop/test/fixtures/web-urls.json")).first { it.exists() }
        val cases = JSONObject(f.readText()).getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONArray(i)
            assertEquals(c.getString(0), c.getBoolean(1), WebGuard.isWebSource(c.getString(0)))
        }
        assertTrue(cases.length() > 25)
    }

    @Test
    fun monitorMeldetVerbindenUndTrennen() {
        VpnMonitor.start(ctx)
        try {
            assertFalse(VpnMonitor.state.value.on)
            val n = connectVpn("100.101.102.103")
            val st = VpnMonitor.state.value
            assertTrue(st.on)
            assertEquals("tun0", st.links.single().iface)
            assertEquals("100.101.102.103", st.address)
            assertEquals("Mesh-VPN", st.label)
            disconnectVpn(n)
            assertFalse(VpnMonitor.state.value.on)
            val wg = connectVpn("10.66.0.2", "wg0")
            assertEquals("WireGuard", VpnMonitor.state.value.label)
            disconnectVpn(wg)
        } finally {
            VpnMonitor.stop()
        }
    }

    @Test
    fun webVideoWartetAufVpnUndHaeltBeiAbbruch() {
        Prefs(ctx).vpnOnlyWeb = true
        val url = "https://videos.example.com/film.mp4"
        val intent = Intent(ctx, PlayerActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.parse(url), "video/mp4")
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
        val activity = controller.get()
        val player = PlayerHolder.get(ctx)
        try {
            idle(500)
            // 1) ohne VPN: nichts geladen, Hinweis „Wartet auf VPN“, Anzeige „Kein VPN“
            assertEquals(0, player.mediaItemCount)
            assertNotNull(activity.ui.vpnWait)
            assertTrue(activity.ui.vpnWait!!.contains("Kein VPN verbunden"))
            assertEquals("Kein VPN", activity.ui.vpnBadge)
            // 2) VPN verbindet: Video startet von selbst
            val n = connectVpn("10.66.0.2", "wg0")
            idle(300)
            assertNull(activity.ui.vpnWait)
            assertEquals("VPN · WireGuard", activity.ui.vpnBadge)
            assertEquals(1, player.mediaItemCount)
            assertEquals(url, player.currentMediaItem?.mediaId)
            // 3) VPN fällt weg: angehalten (Verbindung zu), Stelle bleibt
            disconnectVpn(n)
            idle(300)
            assertNotNull(activity.ui.vpnWait)
            assertTrue(activity.ui.vpnWait!!.contains("VPN wurde getrennt"))
            assertEquals(androidx.media3.common.Player.STATE_IDLE, player.playbackState)
            assertEquals(1, player.mediaItemCount)
            // 4) zurück: weiter
            val n2 = connectVpn("10.66.0.2", "wg0")
            idle(300)
            assertNull(activity.ui.vpnWait)
            assertTrue(player.playWhenReady)
            assertTrue(player.playbackState != androidx.media3.common.Player.STATE_IDLE || activity.ui.error != null)
            disconnectVpn(n2)
            // 5) Heimnetz-Adresse ohne VPN: läuft
            controller.newIntent(Intent(ctx, PlayerActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.parse("http://192.168.178.20:8200/film.mp4"), "video/mp4"))
            idle(300)
            assertNull(activity.ui.vpnWait)
            assertEquals("http://192.168.178.20:8200/film.mp4", player.currentMediaItem?.mediaId)
        } finally {
            Prefs(ctx).vpnOnlyWeb = false
            controller.pause().stop().destroy()
            idle()
        }
    }

    @Test
    fun keineVerbindungOhneVpn() {
        // Netzwerk-Ebene: der HTTP-Stack des Players und das Auslesen von Webseiten verweigern ohne VPN jede Verbindung
        val server = java.net.ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        var connections = 0
        val t = Thread { runCatching { while (true) { server.accept().use { connections++ } } } }.apply { isDaemon = true; start() }
        val p = Prefs(ctx)
        p.vpnOnlyWeb = true
        try {
            assertFalse(VpnMonitor.allowsConnection(ctx, "https://videos.example.com/a.mp4"))
            assertTrue(VpnMonitor.allowsConnection(ctx, "http://192.168.178.20/a.mp4"))
            assertTrue(VpnMonitor.allowsConnection(ctx, "file:///sdcard/a.mp4"))
            // Webseite auslesen (StreamResolver): Sperre greift vor dem Verbindungsaufbau
            val r = com.hexotronic.fluxplayer.net.StreamResolver(ctx, "Test").resolve("https://videos.example.com/seite", emptyMap())
            assertTrue(r.toString(), r is com.hexotronic.fluxplayer.net.StreamResolver.Result.Failed && "VPN" in r.message)
            VpnMonitor.start(ctx)
            val n = connectVpn("10.66.0.2", "wg0")
            assertTrue(VpnMonitor.allowsConnection(ctx, "https://videos.example.com/a.mp4"))
            disconnectVpn(n)
            assertFalse(VpnMonitor.allowsConnection(ctx, "https://videos.example.com/a.mp4"))
            assertEquals(0, connections)
        } finally {
            p.vpnOnlyWeb = false
            VpnMonitor.stop()
            server.close()
            t.join(500)
        }
    }

    @Test
    fun anzeigeUndEinstellungen() {
        val p = Prefs(ctx)
        VpnMonitor.start(ctx)
        try {
            rule.setContent {
                FluxTheme {
                    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
                        Column(Modifier.padding(16.dp)) {
                            Box { VpnChip {} }
                            VpnSettingsContent(p)
                        }
                    }
                }
            }
            rule.waitForIdle()
            rule.onNodeWithText("Kein VPN").assertIsDisplayed()
            rule.onNodeWithText("Kein VPN verbunden").assertIsDisplayed()
            // Schalter „Web-Videos nur mit VPN“ speichert sofort
            rule.onNodeWithText("Web-Videos nur mit VPN").performClick()
            rule.waitForIdle()
            assertTrue(Prefs(ctx).vpnOnlyWeb)
            val n = connectVpn("100.101.102.103")
            rule.waitForIdle()
            rule.onNodeWithText("VPN · Mesh-VPN").assertIsDisplayed()
            rule.onNodeWithText("VPN verbunden").assertIsDisplayed()
            rule.onNode(hasText("NAS und PC direkt erreichbar", substring = true)).assertIsDisplayed()
            shot("android-vpn")
            // „Nur wenn verbunden“: ohne VPN keine Anzeige
            rule.onNodeWithText("Nur wenn verbunden").performClick()
            disconnectVpn(n)
            rule.waitForIdle()
            assertEquals("on", Prefs(ctx).vpnBadge)
            assertEquals(0, rule.onAllNodes(hasText("Kein VPN")).fetchSemanticsNodes().size)
        } finally {
            Prefs(ctx).vpnOnlyWeb = false
            Prefs(ctx).vpnBadge = "always"
            VpnMonitor.stop()
        }
    }

    private fun shot(name: String) {
        val dir = System.getenv("FLUX_SHOTS") ?: return
        Thread.sleep(300)
        rule.waitForIdle()
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        File(dir).mkdirs()
        File(dir, "$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
}
