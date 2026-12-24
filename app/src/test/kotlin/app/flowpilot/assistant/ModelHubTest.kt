package app.flowpilot.assistant

import android.app.DownloadManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Reading Hugging Face's answers, and downloads up to the usable model (no network). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ModelHubTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings = AssistantSettings(context)
    private val voices = VoiceSettings(context)
    private val downloads = ModelDownloads(context, settings, voices)
    private val manager = shadowOf(context.getSystemService(DownloadManager::class.java))
    private val content = "weights".toByteArray()
    private val sha = MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { "%02x".format(it) }
    private val file = HubFile("m.litertlm", content.size.toLong(), sha)
    private val name = ModelIds.fileName("owner/model", "m.litertlm")

    @Test
    fun `only models that can chat on a phone are listed`() {
        val models = HubJson.models(
            """[
            {"id":"a/chat","downloads":2100000,"gated":false,"tags":["litert-lm","license:apache-2.0"],"siblings":[{"rfilename":"README.md"},{"rfilename":"x.litertlm"}]},
            {"id":"a/locked","downloads":5,"gated":"auto","pipeline_tag":"text-generation","siblings":[{"rfilename":"x.litertlm"}]},
            {"id":"a/speech","gated":false,"pipeline_tag":"text-to-speech","siblings":[{"rfilename":"x.litertlm"}]},
            {"id":"a/embeddinggemma","gated":false,"siblings":[{"rfilename":"x.litertlm"}]},
            {"id":"a/x-GGUF","gated":false,"siblings":[{"rfilename":"x.gguf"}]},
            {"id":"a/chip","gated":false,"siblings":[{"rfilename":"x_Google_Tensor_G5.litertlm"}]}]""",
        )
        assertEquals(listOf(HubModel("a/chat", 2_100_000, "apache-2.0"), HubModel("a/locked", 5, "", gated = true)), models)
    }

    @Test
    fun `files for other devices are left out, hidden checksums are ignored`() {
        val sum = "0".repeat(64)
        val files = HubJson.files(
            """[{"type":"file","path":"big.litertlm","size":20,"lfs":{"oid":"$sum"}},
            {"type":"file","path":"sub/small-gpu.litertlm","size":10,"lfs":{"oid":"******"}},
            {"type":"file","path":"m-web.litertlm","size":1},{"type":"file","path":"m.mediatek.mt6993.litertlm","size":1},
            {"type":"file","path":"m_sm8750.litertlm","size":1},{"type":"file","path":"m-Intel_PTL_NPU.litertlm","size":1},{"type":"file","path":"m_NPU_Uncompiled.litertlm","size":1},{"type":"file","path":"m_coreai_4k.litertlm","size":1},{"type":"file","path":"m.task","size":1}]""",
        )
        assertEquals(listOf(HubFile("sub/small-gpu.litertlm", 10), HubFile("big.litertlm", 20, sum)), files)
    }

    @Test
    fun `server models and names`() {
        assertEquals(listOf("a", "qwen3:8b"), HubJson.serverModels("""{"object":"list","data":[{"id":"qwen3:8b"},{"id":"a"}]}"""))
        assertEquals("owner~model~sub-x_y.litertlm", ModelIds.fileName("owner/model", "sub/x y.litertlm"))
        assertEquals("qwen3:8b", ModelIds.serverModel(ModelIds.ofServer("qwen3:8b")))
        assertNull(ModelIds.serverModel("x.litertlm"))
        assertEquals("2.5 GB", ModelText.size(2_481_831_936))
        assertTrue(ModelText.tooBig(5_000_000_000, 8_000_000_000))
        assertFalse(ModelText.tooBig(2_500_000_000, 8_000_000_000))
    }

    /** The download service delivered [bytes] for the running download. */
    private fun arrive(bytes: ByteArray) {
        val dir = context.getExternalFilesDir("models")!!
        File(dir, "$name.part").writeBytes(bytes)
        shadowOf(manager.getRequest(id())).setStatus(DownloadManager.STATUS_SUCCESSFUL)
    }

    private fun id() = context.getSharedPreferences("model_downloads", Context.MODE_PRIVATE).getString(name, null)!!.substringBefore('|').toLong()

    @Test
    fun `a finished download becomes the model in use`() = runBlocking {
        settings.useServer("http://pc:11434/v1/", "")
        settings.useModel("")
        downloads.start(name, file, "https://huggingface.co/x", wifiOnly = true)
        assertTrue(downloads.state.value.containsKey(name))
        assertTrue(settings.state.value.models.isEmpty())
        arrive(content)
        downloads.refresh()
        assertTrue(downloads.state.value.isEmpty())
        assertFalse(downloads.active)
        val state = settings.state.value
        assertEquals(name, state.modelName)
        assertEquals(listOf("m.litertlm" to "owner/model"), state.models.map { it.title to it.origin })
        // the server's address stays for later
        assertNull(state.serverUrl)
        assertEquals("http://pc:11434/v1", state.savedServerUrl)

        settings.removeModel(name)
        assertFalse(settings.state.value.ready)
    }

    @Test
    fun `a damaged download is thrown away`() = runBlocking {
        downloads.start(name, file, "https://huggingface.co/x", wifiOnly = false)
        arrive("wXights".toByteArray())
        downloads.refresh()
        assertEquals("The downloaded file is damaged", downloads.state.value[name]?.error)
        assertTrue(settings.state.value.models.isEmpty())
        assertTrue(context.getExternalFilesDir("models")!!.listFiles()!!.isEmpty())
        // and can be tried again
        downloads.start(name, file, "https://huggingface.co/x", wifiOnly = false)
        assertNull(downloads.state.value[name]?.error)
        downloads.cancel(name)
        assertTrue(downloads.state.value.isEmpty())
    }

    @Test
    fun `gated models need a token`() = runBlocking {
        val hub = HuggingFaceHub()
        assertEquals("https://huggingface.co/a/b/resolve/main/s/x%20y.litertlm", hub.downloadUrl(HubModel("a/b"), HubFile("s/x y.litertlm", 1), null))
        val error = runCatching { hub.downloadUrl(HubModel("a/b", gated = true), file, null) }.exceptionOrNull()
        assertTrue(error is HubAccessException && error is IOException)
    }
}
