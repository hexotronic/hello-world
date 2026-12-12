package app.flowpilot.interfaces

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import app.flowpilot.blocks.AdapterContent
import app.flowpilot.blocks.CustomLayout
import app.flowpilot.blocks.InterfaceContent
import app.flowpilot.blocks.android.RemoteViewsBuilder
import app.flowpilot.engine.BlockFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Custom interface layouts as RemoteViews (RESEARCH §37), applied like a launcher would. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RemoteViewsBuilderTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val uri = "flowpilot://interface/widget/3"

    private fun apply(xml: String, sdk: Int = 36, adapters: Map<String, AdapterContent> = emptyMap()): View {
        val views = RemoteViewsBuilder(context, uri, InterfaceContent(CustomLayout.parse(xml), adapters), sdk).build()
        return views.apply(context, FrameLayout(context))
    }

    private fun View.texts(): List<TextView> = when (this) {
        is TextView -> listOf(this)
        is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).texts() }
        else -> emptyList()
    }

    @Test
    fun `nested elements get their attributes`() {
        val root = apply(
            """
            <LinearLayout xmlns:android="${CustomLayout.ANDROID_NS}" android:orientation="vertical" android:padding="4px"
              android:background="#202020">
              <TextView android:text="Hello" android:textColor="#F00" android:textSize="20px" android:maxLines="2"/>
              <Button android:id="@+id/go" android:text="Go" android:visibility="invisible"/>
            </LinearLayout>
            """.trimIndent(),
        ) as ViewGroup
        val linear = root.getChildAt(0) as LinearLayout
        assertEquals(LinearLayout.VERTICAL, linear.orientation)
        assertEquals(4, linear.paddingTop)
        val (text, button) = linear.texts()
        assertEquals("Hello", text.text.toString())
        assertEquals(0xFFFF0000.toInt(), text.currentTextColor)
        assertEquals(20f, text.textSize)
        assertEquals("Go", button.text.toString())
        assertEquals(View.INVISIBLE, button.visibility)
        assertTrue(button.hasOnClickListeners())
        assertTrue(!text.hasOnClickListeners())
    }

    @Test
    fun `elements Android can't show in a widget yet are reported`() {
        val error = runCatching { apply("""<CheckBox xmlns:android="${CustomLayout.ANDROID_NS}"/>""", sdk = 30) }.exceptionOrNull()
        assertTrue(error is BlockFailure && error.message!!.contains("needs Android 12"))
        val color = runCatching { apply("""<TextView xmlns:android="${CustomLayout.ANDROID_NS}" android:textColor="red"/>""") }.exceptionOrNull()
        assertTrue(color is BlockFailure && color.message!!.contains("textColor"))
    }

    @Test
    fun `setters called by name exist on the views`() {
        val root = apply(
            """
            <LinearLayout xmlns:android="${CustomLayout.ANDROID_NS}" android:gravity="center">
              <TextView android:text="x" android:gravity="end|center_vertical" android:hint="h" android:enabled="false"/>
              <TextClock android:format24Hour="HH:mm" android:timeZone="UTC"/>
              <ViewFlipper android:flipInterval="500"><TextView android:text="a"/><TextView android:text="b"/></ViewFlipper>
              <ProgressBar style="?android:attr/progressBarStyleHorizontal" android:max="10" android:progress="3"/>
              <GridView android:numColumns="3"/>
              <Switch android:id="@+id/s" android:checked="true" android:text="On"/>
            </LinearLayout>
            """.trimIndent(),
        )
        val text = root.texts().first()
        assertEquals(android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL, text.gravity)
        assertEquals("h", text.hint.toString())
        assertTrue(!text.isEnabled)
        val switch = root.texts().filterIsInstance<android.widget.Switch>().single()
        assertTrue(switch.isChecked)
    }

    @Test
    fun `bold text and a list adapter build`() {
        val root = apply(
            """<LinearLayout xmlns:android="${CustomLayout.ANDROID_NS}"><TextView android:text="B" android:textStyle="bold"/>""" +
                """<ListView android:id="@+id/list"/></LinearLayout>""",
            adapters = mapOf("list" to AdapterContent(2, mapOf(0 to CustomLayout.parse("""<TextView xmlns:android="${CustomLayout.ANDROID_NS}" android:text="one"/>""")))),
        )
        assertEquals("B", root.texts().first().text.toString())
    }
}
