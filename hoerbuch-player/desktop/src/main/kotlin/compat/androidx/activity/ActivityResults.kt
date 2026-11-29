package androidx.activity.result.contract

import android.net.Uri
import androidx.activity.result.PickVisualMediaRequest
import io.github.hexotronic.lauscher.desktop.FileDialogs

/**
 * Android's "pick a file / folder / image" contracts, answered by the desktop's own dialogs.
 * [run] is called on the UI thread and shows a modal dialog.
 */
abstract class ActivityResultContract<I, O> {
    abstract fun run(input: I): O
}

class ActivityResultContracts private constructor() {
    class OpenDocumentTree : ActivityResultContract<Uri?, Uri?>() {
        override fun run(input: Uri?): Uri? = FileDialogs.openFolder("Ordner wählen")?.let(Uri::fromFile)
    }

    class OpenDocument : ActivityResultContract<Array<String>, Uri?>() {
        override fun run(input: Array<String>): Uri? =
            FileDialogs.openFiles("Datei öffnen", input, multiple = false).firstOrNull()?.let(Uri::fromFile)
    }

    class OpenMultipleDocuments : ActivityResultContract<Array<String>, List<Uri>>() {
        override fun run(input: Array<String>): List<Uri> = FileDialogs.openFiles("Dateien öffnen", input, multiple = true).map(Uri::fromFile)
    }

    class GetContent : ActivityResultContract<String, Uri?>() {
        override fun run(input: String): Uri? = FileDialogs.openFiles("Datei öffnen", arrayOf(input), multiple = false).firstOrNull()?.let(Uri::fromFile)
    }

    class CreateDocument(private val mimeType: String) : ActivityResultContract<String, Uri?>() {
        override fun run(input: String): Uri? = FileDialogs.saveFile("Speichern unter", input)?.let(Uri::fromFile)
    }

    class PickVisualMedia : ActivityResultContract<PickVisualMediaRequest, Uri?>() {
        override fun run(input: PickVisualMediaRequest): Uri? =
            FileDialogs.openFiles("Bild wählen", arrayOf("image/*"), multiple = false).firstOrNull()?.let(Uri::fromFile)

        sealed interface VisualMediaType
        object ImageOnly : VisualMediaType
        object VideoOnly : VisualMediaType
        object ImageAndVideo : VisualMediaType
    }

    /** Desktop apps may use the microphone without asking (Windows asks on its own, once). */
    class RequestPermission : ActivityResultContract<String, Boolean>() {
        override fun run(input: String): Boolean = true
    }
}
