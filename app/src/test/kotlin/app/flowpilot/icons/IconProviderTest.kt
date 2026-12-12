package app.flowpilot.icons

import android.net.Uri
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import app.flowpilot.ui.dialog.filterIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Icon pick?: the icon set, its URIs and the PNG rendering (RESEARCH §36). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class IconProviderTest {
    @Test
    fun `catalog names are URI friendly`() {
        assertTrue(IconCatalog.icons.size >= 150)
        assertTrue(IconCatalog.icons.keys.all { Regex("[a-z0-9_]+").matches(it) })
    }

    @Test
    fun `no two icons look the same`() {
        fun paths(group: VectorGroup): List<Any> = group.flatMap { node ->
            when (node) {
                is VectorGroup -> paths(node)
                is VectorPath -> listOf(node.pathData)
            }
        }
        val same = IconCatalog.icons.entries.groupBy({ paths(it.value.root) }, { it.key }).values.filter { it.size > 1 }
        assertTrue("same look: $same", same.isEmpty())
    }

    @Test
    fun `URIs map back to catalog names`() {
        val uri = IconProvider.uriOf("app.flowpilot", "home")
        assertEquals("content://app.flowpilot.icons/home.png", uri)
        assertEquals("home", IconProvider.nameOf(uri))
        assertEquals("home", IconProvider.nameOf(Uri.parse("$uri?size=48")))
        assertNull(IconProvider.nameOf("content://app.flowpilot.icons/no_such_icon.png"))
        assertNull(IconProvider.nameOf(null as String?))
    }

    @Test
    fun `search needs every word`() {
        val names = listOf("light_mode", "lightbulb", "dark_mode", "home")
        assertEquals(listOf("light_mode", "lightbulb"), filterIcons(names, "light"))
        assertEquals(listOf("light_mode"), filterIcons(names, "Light mode"))
        assertEquals(names, filterIcons(names, "  "))
    }

    @Test
    fun `rendering draws white pixels inside the square`() {
        val bitmap = IconProvider.render(IconCatalog.icons.getValue("home"), 48)
        assertEquals(48, bitmap.width)
        val pixels = IntArray(48 * 48).also { bitmap.getPixels(it, 0, 48, 0, 0, 48, 48) }
        val opaque = pixels.count { (it ushr 24) > 200 }
        assertTrue("opaque pixels: $opaque", opaque in 200..(48 * 48 - 200))
        assertTrue(pixels.filter { (it ushr 24) > 200 }.all { it and 0xFFFFFF == 0xFFFFFF })
    }
}
