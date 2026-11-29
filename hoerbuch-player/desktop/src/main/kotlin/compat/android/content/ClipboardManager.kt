package android.content

import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor

/** The system clipboard (text only), as Android's ClipboardManager. */
class ClipboardManager {
    val primaryClip: ClipData?
        get() = runCatching {
            val clipboard = Toolkit.getDefaultToolkit().systemClipboard
            if (!clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor)) return null
            ClipData(clipboard.getData(DataFlavor.stringFlavor) as String)
        }.getOrNull()
}

class ClipData(private val text: String) {
    val itemCount: Int get() = 1

    fun getItemAt(index: Int): Item = Item(text)

    class Item(val text: CharSequence) {
        fun coerceToText(context: Context): CharSequence = text
    }
}
