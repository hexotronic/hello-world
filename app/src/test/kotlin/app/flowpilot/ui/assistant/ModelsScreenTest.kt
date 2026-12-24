package app.flowpilot.ui.assistant

import android.net.Uri
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.flowpilot.assistant.AssistantSettingsState
import app.flowpilot.assistant.HubFile
import app.flowpilot.assistant.HubModel
import app.flowpilot.assistant.HubSort
import app.flowpilot.assistant.LocalModel
import app.flowpilot.assistant.ModelDownload
import app.flowpilot.assistant.ModelIds
import app.flowpilot.assistant.VoiceEntry
import app.flowpilot.assistant.VoiceOffer
import app.flowpilot.assistant.VoiceSettingsState
import app.flowpilot.ui.theme.FlowPilotTheme
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The window for choosing an AI model. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ModelsScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private val actions = object : ModelsActions {
        override fun search(query: String) { calls += "search $query" }
        override fun sort(sort: HubSort) { calls += "sort $sort" }
        override fun open(model: HubModel) { calls += "open ${model.id}" }
        override fun download(model: HubModel, file: HubFile) { calls += "download ${file.path}" }
        override fun cancel(fileName: String) { calls += "cancel $fileName" }
        override fun setWifiOnly(on: Boolean) { calls += "wifi $on" }
        override fun askToken(model: HubModel?) { calls += "token ${model?.id}" }
        override fun saveToken(token: String) { calls += "save token" }
        override fun use(model: LocalModel) { calls += "use ${model.fileName}" }
        override fun delete(model: LocalModel) { calls += "delete ${model.fileName}" }
        override fun import(uri: Uri) { calls += "import" }
        override fun loadServer(url: String) { calls += "load $url" }
        override fun useServer(url: String, model: String) { calls += "server $url $model" }
        override fun downloadVoice(offer: VoiceOffer) { calls += "voice ${offer.path}" }
        override fun useVoice(fileName: String, voice: String?) { calls += "use voice $voice" }
        override fun sample(fileName: String) { calls += "sample" }
        override fun deleteVoice(fileName: String) { calls += "delete voice" }
        override fun setSpeakAnswers(on: Boolean) { calls += "speak $on" }
        override fun setKeepMillis(millis: Long) { calls += "keep $millis" }
        override fun freeMemory() { calls += "free" }
    }
    private val gemma = HubModel("litert-community/gemma-4-E2B-it-litert-lm", 2_132_906, "apache-2.0")
    private val locked = HubModel("litert-community/Gemma3-1B-IT", 11_696, "gemma", gated = true)
    private val files = listOf(HubFile("small.litertlm", 600_000_000), HubFile("gemma-4-E2B-it.litertlm", 2_481_831_936), HubFile("big.litertlm", 7_000_000_000))
    private val smallName = ModelIds.fileName(gemma.id, "small.litertlm")
    private val state = ModelsUiState(found = listOf(gemma, locked), open = gemma.id, files = mapOf(gemma.id to files), memoryBytes = 8_000_000_000)
    private val settings = AssistantSettingsState(smallName, emptySet(), false, savedServerUrl = "http://pc:11434/v1", models = listOf(LocalModel(smallName, 600_000_000)))

    private fun show(state: ModelsUiState = this.state, tab: Int, downloads: Map<String, ModelDownload> = emptyMap()) =
        compose.setContent { FlowPilotTheme { ModelsScreen(state, settings, downloads, actions, {}, tab) } }

    @Test
    fun `search results open into files with size and warning`() {
        val name = ModelIds.fileName(gemma.id, files[1].path)
        show(tab = 1, downloads = mapOf(name to ModelDownload(name, 900_000_000, files[1].bytes, "Waiting for Wi-Fi")))
        captureScreenRoboImage("build/outputs/roborazzi/models_hub.png")
        compose.onNodeWithText("In use").assertIsNotEnabled()
        compose.onNodeWithText("900 MB / 2.5 GB · Waiting for Wi-Fi").assertExists()
        compose.onNodeWithText("Probably too big", substring = true).assertExists()
        compose.onNodeWithContentDescription("Download big.litertlm").performClick()
        compose.onNodeWithContentDescription("Cancel download").performClick()
        compose.onNodeWithText("Gemma3-1B-IT").performClick()
        compose.onNodeWithText("Newest").performClick()
        assertEquals(listOf("download big.litertlm", "cancel $name", "open ${locked.id}", "sort NEWEST"), calls)
    }

    @Test
    fun `models on the phone are used and deleted after asking`() {
        show(tab = 0)
        compose.onNodeWithText("small.litertlm").performClick()
        compose.onNodeWithContentDescription("Delete small.litertlm").performClick()
        assertEquals(listOf("use $smallName"), calls)
        compose.onNodeWithText("Delete").performClick()
        assertEquals("delete $smallName", calls.last())
    }

    @Test
    fun `a server's models are listed`() {
        show(state.copy(serverModels = listOf("gemma4:12b", "qwen3:8b")), tab = 2)
        compose.onNodeWithText("Server").assertIsSelected()
        compose.onNodeWithText("qwen3:8b").performClick()
        assertEquals(listOf("server http://pc:11434/v1 qwen3:8b"), calls)
    }

    @Test
    fun `voices are downloaded, tried and chosen`() {
        val english = VoiceOffer.ALL.first { "phonon" in it.path }.fileName
        val voices = VoiceSettingsState(
            models = listOf(LocalModel(english, 87_205_888)), model = english,
            voices = mapOf(english to listOf(VoiceEntry("freya", "en-US"), VoiceEntry("lukas", "en-US"))),
        )
        compose.setContent { FlowPilotTheme { ModelsScreen(state, settings, emptyMap(), actions, {}, 3, voices = voices) } }
        captureScreenRoboImage("build/outputs/roborazzi/models_voices.png")
        compose.onNodeWithContentDescription("Download Pocket TTS German").performClick()
        compose.onNodeWithContentDescription("Listen to Phonon").performClick()
        compose.onNodeWithText("Lukas (English (United States))").performClick()
        assertEquals(listOf("voice pocket_tts_de_int8.litertlm", "sample", "use voice lukas"), calls)
    }

    @Test
    fun `memory can be freed and its use limited`() {
        compose.setContent { FlowPilotTheme { ModelsScreen(state, settings, emptyMap(), actions, {}, 0, inMemory = listOf("small.litertlm")) } }
        captureScreenRoboImage("build/outputs/roborazzi/models_memory.png")
        compose.onNodeWithText("Free").performClick()
        compose.onNodeWithText("Not at all").performClick()
        assertEquals(listOf("free", "keep 0"), calls)
    }
}
