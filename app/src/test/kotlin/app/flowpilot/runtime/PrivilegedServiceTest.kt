package app.flowpilot.runtime

import android.content.Context
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import app.flowpilot.blocks.android.OwnPrivilegedService
import app.flowpilot.blocks.android.PrivilegedMain
import app.flowpilot.blocks.android.PrivilegedService
import app.flowpilot.blocks.android.WirelessAdb
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBinder

/** Handing over the own privileged service, and who may do it (RESEARCH §59). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class PrivilegedServiceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val provider = Robolectric.setupContentProvider(
        Class.forName("app.flowpilot.blocks.android.PrivilegedProvider").asSubclass(android.content.ContentProvider::class.java),
        "app.flowpilot.privileged",
    )

    /** Records the "end" call; a service of this version unless told otherwise. */
    private class Service : Binder() {
        var ended = 0
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == 16777115) ended++
            return true
        }
    }

    private fun hand(service: Binder?, version: Int = 8): Bundle? = provider.call(
        "service", null,
        Bundle().apply {
            putBinder("binder", service)
            putInt("version", version)
            putInt("port", 1)
        },
    )

    @After
    fun reset() {
        OwnPrivilegedService.stop()
        ShadowBinder.reset()
    }

    @Test
    fun `only shell and root may hand over a service`() {
        ShadowBinder.setCallingUid(10_321)
        assertThrows(SecurityException::class.java) { hand(Service()) }
        assertNull(OwnPrivilegedService.binder())
        ShadowBinder.setCallingUid(Process.SHELL_UID)
        val service = Service()
        assertTrue(hand(service)!!.getBoolean("accepted"))
        assertEquals(service, OwnPrivilegedService.binder())
        assertEquals(OwnPrivilegedService.User.SHELL, OwnPrivilegedService.user.value)
        assertNull(provider.query(Uri.parse("content://app.flowpilot.privileged"), null, null, null, null))
    }

    @Test
    fun `a new service replaces the old one and an outdated one is ended`() {
        ShadowBinder.setCallingUid(Process.ROOT_UID)
        val first = Service()
        val second = Service()
        hand(first)
        hand(first)
        assertEquals(0, first.ended)
        hand(second)
        assertEquals(1, first.ended)
        assertEquals(OwnPrivilegedService.User.ROOT, OwnPrivilegedService.user.value)
        val outdated = Service()
        assertFalse(hand(outdated, version = 7)!!.getBoolean("accepted"))
        assertEquals(1, outdated.ended)
        assertEquals(second, OwnPrivilegedService.binder())
        OwnPrivilegedService.stop()
        assertEquals(1, second.ended)
        assertNull(OwnPrivilegedService.user.value)
    }

    @Test
    fun `the service itself answers only FlowPilot`() {
        checkNotNull(Looper.getMainLooper())
        val service = PrivilegedService(null, 10_100)
        fun run(uid: Int): String {
            ShadowBinder.setCallingUid(uid)
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            data.writeInterfaceToken("app.flowpilot.privileged")
            data.writeStringArray(arrayOf("echo", "hi"))
            data.writeString(null)
            data.setDataPosition(0)
            service.transact(1, data, reply, 0)
            reply.setDataPosition(0)
            // Binder answers a refused call with the exception; a call that ran answers the exit code 0
            reply.readException()
            return reply.readString().orEmpty()
        }
        assertEquals("hi\n", run(10_100))
        assertThrows(SecurityException::class.java) { run(10_101) }
    }

    @Test
    fun `the hidden methods of the service and the pairing exist in Android`() {
        val string = String::class.java
        val int = Int::class.javaPrimitiveType
        val binder = android.os.IBinder::class.java
        val manager = Class.forName("android.app.IActivityManager")
        assertEquals(manager, Class.forName("android.app.ActivityManagerNative").getDeclaredMethod("getDefault").returnType)
        manager.getMethod("getContentProviderExternal", string, int, binder, string)
        manager.getMethod("removeContentProviderExternalAsUser", string, binder, int)
        Class.forName("android.app.ContentProviderHolder").getField("provider")
        Class.forName("android.content.IContentProvider")
            .getMethod("call", android.content.AttributionSource::class.java, string, string, string, Bundle::class.java)
        Class.forName("com.android.org.conscrypt.Conscrypt")
            .getMethod("exportKeyingMaterial", javax.net.ssl.SSLSocket::class.java, string, ByteArray::class.java, int)
        // app_process looks for a static main(String[])
        val main = PrivilegedMain::class.java.getMethod("main", Array<String>::class.java)
        assertTrue(java.lang.reflect.Modifier.isStatic(main.modifiers))
        assertTrue(WirelessAdb.command(context), WirelessAdb.command(context).contains(" app.flowpilot.blocks.android.PrivilegedMain "))
    }

    @Test
    fun `pairing input takes the code with or without port`() {
        assertEquals(PairingInput("123456", null), PairingInput.parse(" 123456 "))
        assertEquals(PairingInput("012345", 37155), PairingInput.parse("37155 012345"))
        assertEquals(PairingInput("123456", 37155), PairingInput.parse("192.168.0.5:37155 123456"))
        for (bad in listOf("", "12345", "1234567", "abcdef", "99999 123456", "x 123456")) assertNull(bad, PairingInput.parse(bad))
    }
}
