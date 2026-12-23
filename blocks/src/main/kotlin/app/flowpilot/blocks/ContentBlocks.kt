package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamPicker
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.toText
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.util.Base64

/** Account pick?: lets the user choose an account with the system account chooser. */
class AccountPickBlock(ui: UiHosts) : DialogBlock(ui) {
    override val typeId = "content.account_pick"
    override val displayName = "Account pick?"
    override val description = "Lets the user choose an account. The fiber pauses until an account was chosen (YES), " +
        "the dialog was cancelled or the timeout expired (NO). The flow only gets the account's name, never its credentials."
    override val category = BlockCategory.CONTENT
    override val params = listOf(
        ParamSpec("accountType", "Account type", ParamType.TEXT, suggestions = listOf("com.google"),
            help = "Type of account to choose from, e.g. com.google; default is any."),
    ) + DIALOG_TAIL
    override val outputs = listOf(OutputSpec("name", "Account name"), OutputSpec("type", "Account type"))

    override fun summary(block: Block) = block.paramText("accountType")?.let { "$displayName $it" } ?: displayName

    override fun request(ctx: BlockContext) =
        DialogRequest.AccountPick(null, ctx.text("accountType")?.trim()?.takeIf { it.isNotEmpty() })

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val values = (result as? DialogResult.Picked)?.values ?: return Port.NO
        ctx.setOutput("name", Value.of(values.getOrNull(0)))
        ctx.setOutput("type", Value.of(values.getOrNull(1)))
        return Port.YES
    }
}

/** Content pick?: lets the user choose content of another app with the system chooser. */
class ContentPickBlock(ui: UiHosts) : DialogBlock(ui) {
    override val typeId = "content.pick"
    override val displayName = "Content pick?"
    override val description = "Lets the user choose content provided by other apps. The fiber pauses until content " +
        "was chosen (YES), the dialog was cancelled or the timeout expired (NO). The URI may only be readable by " +
        "FlowPilot; use Content read to copy the content to a file."
    override val category = BlockCategory.CONTENT
    override val params = listOf(
        ParamSpec("mimeType", "Content MIME type", ParamType.TEXT, suggestions = listOf("image/*", "audio/*", "video/*", "text/plain"),
            help = "MIME type of the content to choose, e.g. image/*; default is any content."),
        ParamSpec("persistent", "Persistent", ParamType.BOOLEAN, Value.FALSE,
            help = "Use the Storage Access Framework, for content that must stay accessible for a longer time."),
    ) + DIALOG_TAIL
    override val outputs = listOf(OutputSpec("uri", "Content URI"), OutputSpec("mimeType", "Content MIME type"))

    override fun summary(block: Block) = block.paramText("mimeType")?.let { "$displayName $it" } ?: displayName

    override fun request(ctx: BlockContext) = DialogRequest.ContentPick(
        null, ctx.text("mimeType")?.trim()?.takeIf { it.isNotEmpty() }, ctx.param("persistent").truthy,
    )

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val values = (result as? DialogResult.Picked)?.values ?: return Port.NO
        ctx.setOutput("uri", Value.of(values.getOrNull(0)))
        ctx.setOutput("mimeType", Value.of(values.getOrNull(1)))
        return Port.YES
    }
}

internal val CONTENT_URI = ParamSpec(
    "uri", "Content URI", ParamType.TEXT,
    suggestions = listOf(
        "content://com.android.contacts/contacts", "content://com.android.calendar/events", "content://call_log/calls",
        "content://sms/inbox", "content://sms/sent", "content://media/external/images/media",
        "content://settings/system", "content://settings/secure", "content://settings/global",
    ),
)

/** Content changed: awaits a change of content provided by another app. */
class ContentChangedBlock(private val hosts: ContentHosts) : BlockDefinition {
    override val typeId = "content.changed"
    override val displayName = "Content changed"
    override val description = "Awaits a change in content provided by another app, such as contacts or calendar " +
        "events. The fiber pauses until the content was changed."
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val params = listOf(
        CONTENT_URI.copy(help = "URI of the content to watch."),
        ParamSpec("descendants", "Descendants", ParamType.BOOLEAN, Value.FALSE,
            help = "Also await changes of content below the URI."),
    )
    override val outputs = listOf(OutputSpec("uri", "Content URI", "URI of the changed content."))

    override fun summary(block: Block) = block.paramText("uri")?.let { "$displayName $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val uri = ctx.text("uri")?.trim()?.takeIf { it.isNotEmpty() } ?: invalidArgument("Content URI", "is required")
        val descendants = ctx.param("descendants").truthy
        val changed = ctx.waitFor { hosts.content.awaitChange(uri, descendants) }
        ctx.setOutput("uri", Value.of(changed))
        return Port.OK
    }
}

/** Decoded `data:` URI: MIME type and bytes (RFC 2397). */
internal fun decodeDataUri(uri: String): Pair<String?, ByteArray> {
    val comma = uri.indexOf(',')
    if (!uri.startsWith("data:", ignoreCase = true) || comma < 0) invalidArgument("Content URI", "isn't a valid data: URI")
    val meta = uri.substring(5, comma)
    val data = uri.substring(comma + 1)
    val base64 = meta.endsWith(";base64", ignoreCase = true)
    val mime = meta.removeSuffix(";base64").substringBefore(';').takeIf { it.isNotEmpty() }
    val bytes = if (base64) {
        try {
            Base64.getMimeDecoder().decode(URLDecoder.decode(data, "UTF-8"))
        } catch (_: IllegalArgumentException) {
            invalidArgument("Content URI", "contains invalid Base64")
        }
    } else {
        percentDecode(data)
    }
    return (mime ?: "text/plain") to bytes
}

/** Percent-decoding without turning '+' into a space (URIs, unlike form data). */
private fun percentDecode(text: String): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c == '%' && i + 2 < text.length) {
            val hi = Character.digit(text[i + 1], 16)
            val lo = Character.digit(text[i + 2], 16)
            if (hi >= 0 && lo >= 0) {
                out.write((hi shl 4) + lo)
                i += 3
                continue
            }
        }
        out.write(c.toString().toByteArray(Charsets.UTF_8))
        i++
    }
    return out.toByteArray()
}

/** A file name that doesn't exist yet in [dir]: [name], else "name (1).ext", "name (2).ext", … */
internal fun uniqueFile(dir: File, name: String): File {
    var file = File(dir, name)
    var n = 1
    val base = name.substringBeforeLast('.', name)
    val ext = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
    while (file.exists()) file = File(dir, "$base (${n++})$ext")
    return file
}

/** Content read: copies content of another app (or a data:/file: URI) to a file on the external storage. */
class ContentReadBlock(private val hosts: ContentHosts) : BlockDefinition {
    override val typeId = "content.read"
    override val displayName = "Content read"
    override val description = "Copies content provided by another app to the external storage. The fiber pauses " +
        "until it's copied. Supports android.resource:, content: (binary content like images, not contacts), data: " +
        "and file: URIs."
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val permissions = listOf(ContentPermissions.allFiles)
    override val params = listOf(
        CONTENT_URI.copy(help = "URI of the source content."),
        ParamSpec("destination", "Destination path", ParamType.TEXT, picker = ParamPicker.FILE_FOLDER,
            help = "File, or directory for a file with an automatic name; default is the Download directory."),
    )
    override val outputs = listOf(
        OutputSpec("file", "Content file", "Path of the saved file."),
        OutputSpec("displayName", "Content display name"),
        OutputSpec("mimeType", "Content MIME type"),
    )

    override fun summary(block: Block) = block.paramText("uri")?.let { "$displayName $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val uri = ctx.text("uri")?.trim()?.takeIf { it.isNotEmpty() } ?: invalidArgument("Content URI", "is required")
        val storage = hosts.storage
        storage.checkAccess()
        val destination = ctx.text("destination")?.trim()?.takeIf { it.isNotEmpty() }
        val content = hosts.content
        val (file, name, mime) = hosts.fileIo {
            val scheme = uri.substringBefore(':', "").lowercase()
            var displayName: String?
            var mime: String?
            val input: InputStream
            when (scheme) {
                "data" -> {
                    val (type, bytes) = decodeDataUri(uri)
                    displayName = null
                    mime = type
                    input = bytes.inputStream()
                }
                "file", "" -> {
                    val source = if (scheme == "file") File(java.net.URI(uri)) else storage.resolve(uri)
                    if (!source.isFile) notFound(source)
                    displayName = source.name
                    mime = content.mimeTypeOf(source.name)
                    input = source.inputStream()
                }
                else -> {
                    val info = content.info(uri)
                    displayName = info.displayName
                    mime = info.mimeType ?: info.displayName?.let(content::mimeTypeOf)
                    input = content.open(uri)
                }
            }
            val dest = destination?.let(storage::resolve) ?: File(storage.root, "Download")
            val target = if (destination == null || dest.isDirectory || destination.endsWith("/")) {
                if (!dest.isDirectory && !dest.mkdirs()) throw IOException("Can't create directory ${dest.path}")
                val ext = mime?.let(::extensionFor)?.let { ".$it" }.orEmpty()
                val name = (displayName ?: uri.substringAfterLast('/').substringBefore('?').takeIf { it.isNotBlank() && scheme != "data" })
                    ?.replace('/', '_')
                    ?: "content$ext"
                uniqueFile(dest, name)
            } else {
                dest.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw IOException("Can't create directory ${it.path}") }
                dest
            }
            input.use { i -> target.outputStream().use { o -> i.copyTo(o) } }
            if (displayName == null) displayName = target.name
            if (mime == null) mime = content.mimeTypeOf(target.name)
            Triple(target, displayName, mime)
        }
        ctx.setOutput("file", Value.of(file.path))
        ctx.setOutput("displayName", Value.of(name))
        ctx.setOutput("mimeType", Value.of(mime))
        return Port.OK
    }

    /** Common file extensions of MIME types, for automatic names of data: content. */
    private fun extensionFor(mime: String): String? = when (mime.lowercase()) {
        "text/plain" -> "txt"
        "text/html" -> "html"
        "application/json" -> "json"
        "image/png" -> "png"
        "image/jpeg" -> "jpg"
        "image/gif" -> "gif"
        "application/pdf" -> "pdf"
        else -> null
    }
}

/** Content write: copies a file on the external storage to a content URI. */
class ContentWriteBlock(private val hosts: ContentHosts) : BlockDefinition {
    override val typeId = "content.write"
    override val displayName = "Content write"
    override val description = "Copies the content of a file on the external storage to a content provider. The fiber " +
        "pauses until it's copied."
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val permissions = listOf(ContentPermissions.allFiles)
    override val params = listOf(
        ParamSpec("path", "Source path", ParamType.TEXT, help = "Path of the file with the content.", picker = ParamPicker.FILE),
        CONTENT_URI.copy(help = "Target URI for the content."),
        ParamSpec("mode", "Open mode", ParamType.CHOICE, Value.Text("w"),
            choices = listOf(
                Choice("w", "Write"), Choice("wt", "Write, truncate"), Choice("wa", "Write, append"),
                Choice("rw", "Read & write"), Choice("rwt", "Read & write, truncate"),
            ),
            help = "How the URI is opened; the content provider may ignore it. Default is Write."),
    )

    override fun summary(block: Block) = block.paramText("uri")?.let { "$displayName $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        hosts.storage.checkAccess()
        val source = hosts.storage.resolve(ctx.requiredPath("path", "Source path"))
        val uri = ctx.text("uri")?.trim()?.takeIf { it.isNotEmpty() } ?: invalidArgument("Content URI", "is required")
        val mode = ctx.text("mode") ?: "w"
        hosts.fileIo {
            if (!source.isFile) notFound(source)
            source.inputStream().use { i -> hosts.content.openOutput(uri, mode).use { o -> i.copyTo(o) } }
        }
        return Port.OK
    }
}

/** Content query: queries content of another app (contacts, calendar, SMS, settings …). */
class ContentQueryBlock(private val hosts: ContentHosts) : BlockDefinition {
    override val typeId = "content.query"
    override val displayName = "Content query"
    override val description = "Queries content provided by another app, such as contacts or calendar events. The " +
        "fiber pauses until the content was retrieved. Binary (blob) columns are left out. Reading contacts, calendar " +
        "or SMS needs the matching Android permission, granted in the app info."
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val params = listOf(
        CONTENT_URI.copy(help = "URI of the content to query."),
        ParamSpec("columns", "Columns", ParamType.ANY, help = "Comma separated list or array of columns; default is all."),
        ParamSpec("where", "Where clause", ParamType.TEXT, help = "SQL WHERE clause selecting part of the content; default is all."),
        ParamSpec("whereArgs", "Parameters", ParamType.ANY, help = "Array of values replacing each ? in the Where clause."),
        ParamSpec("orderBy", "Order by", ParamType.TEXT, help = "Sort order, e.g. date DESC; default is no order."),
        ParamSpec("offset", "Offset", ParamType.NUMBER, help = "Offset of the first row in the result; default 0."),
        ParamSpec("limit", "Limit", ParamType.NUMBER, help = "Maximum number of rows; default and maximum is 500."),
        ParamSpec("resultType", "Result type", ParamType.CHOICE, Value.Text("arrays"),
            choices = listOf(
                Choice("arrays", "Rows as arrays"), Choice("dictionaries", "Rows as dictionaries"), Choice("concatenated", "Concatenated rows"),
            ),
            help = "Rows as arrays: an array of rows, each an array of column values. Rows as dictionaries: each row a " +
                "dictionary by column name. Concatenated rows: one flat array of all values."),
    )
    override val outputs = listOf(OutputSpec("result", "Result"))

    override fun summary(block: Block) = block.paramText("uri")?.let { "$displayName $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val uri = ctx.text("uri")?.trim()?.takeIf { it.isNotEmpty() } ?: invalidArgument("Content URI", "is required")
        val columns = textList(ctx.param("columns")).takeIf { it.isNotEmpty() }
        val args = when (val v = ctx.param("whereArgs")) {
            Value.Null -> emptyList()
            is Value.Arr -> v.items.map { it.toText() }
            else -> listOf(v.toText())
        }
        val offset = ctx.number("offset", "Offset")?.toInt() ?: 0
        val limit = (ctx.number("limit", "Limit")?.toInt() ?: MAX_ROWS).coerceIn(0, MAX_ROWS)
        if (offset < 0) invalidArgument("Offset", "must not be negative")
        val type = ctx.text("resultType") ?: "arrays"
        val where = ctx.text("where")?.takeIf { it.isNotBlank() }
        val orderBy = ctx.text("orderBy")?.takeIf { it.isNotBlank() }
        val result = hosts.fileIo { hosts.content.query(uri, columns, where, args, orderBy, offset, limit) }
        ctx.setOutput("result", toValue(result, type))
        return Port.OK
    }

    companion object {
        const val MAX_ROWS = 500

        fun cell(value: Any?): Value = when (value) {
            null -> Value.Null
            is Long -> Value.of(value)
            is Int -> Value.of(value)
            is Double -> Value.of(value)
            is Float -> Value.of(value.toDouble())
            else -> Value.of(value.toString())
        }

        fun toValue(result: QueryResult, type: String): Value = when (type) {
            "dictionaries" -> Value.Arr(result.rows.mapTo(ArrayList()) { row ->
                Value.Dict(LinkedHashMap<String, Value>().apply { result.columns.forEachIndexed { i, c -> put(c, cell(row.getOrNull(i))) } })
            })
            "concatenated" -> Value.Arr(result.rows.flatMapTo(ArrayList()) { row -> row.map(::cell) })
            "arrays" -> Value.Arr(result.rows.mapTo(ArrayList()) { row -> Value.Arr(row.mapTo(ArrayList(), ::cell)) })
            else -> invalidArgument("Result type", "unknown result type '$type'")
        }
    }
}

/** Texts of an argument that is an array or a comma separated list. */
internal fun textList(value: Value): List<String> = when (value) {
    Value.Null -> emptyList()
    is Value.Arr -> value.items.map { it.toText().trim() }
    else -> value.toText().split(',').map { it.trim() }
}.filter { it.isNotEmpty() }

/** Content view: opens content, a web page or a file for viewing in another app. */
class ContentViewBlock(private val hosts: ContentHosts) : BlockDefinition {
    override val typeId = "content.view"
    override val displayName = "Content view"
    override val description = "Opens content for viewing: a content URI of a contact or event, a web URL, or the " +
        "path of an image or text file. The fiber proceeds at once. From the background this needs the \"appear on " +
        "top\" privilege."
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("uri", "URI", ParamType.TEXT, help = "URI or file path to view.", picker = ParamPicker.FILE),
        ParamSpec("mimeType", "MIME type", ParamType.TEXT, help = "MIME type of the content; default is guessed from the URI.", picker = ParamPicker.MIME_TYPE),
        ParamSpec("package", "Package", ParamType.TEXT, picker = ParamPicker.PACKAGE, help = "Package name of the app to use; default is the system's choice."),
        ParamSpec("chooser", "Chooser", ParamType.BOOLEAN, Value.FALSE, help = "Let the user choose the app; ignored if Package is set."),
    )

    override fun summary(block: Block) = block.paramText("uri")?.let { "View $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val uri = ctx.text("uri")?.trim()?.takeIf { it.isNotEmpty() } ?: invalidArgument("URI", "is required")
        val target = if (uri.contains("://") || uri.matches(Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:.*")) && !uri.startsWith("/")) {
            uri
        } else {
            hosts.storage.resolve(uri).path
        }
        try {
            hosts.content.view(
                target,
                ctx.text("mimeType")?.trim()?.takeIf { it.isNotEmpty() },
                ctx.text("package")?.trim()?.takeIf { it.isNotEmpty() },
                ctx.param("chooser").truthy,
            )
        } catch (e: BlockFailure) {
            throw e
        } catch (e: RuntimeException) {
            throw BlockFailure(e.message ?: "No app can view $uri", "ActivityNotFoundException", e)
        }
        return Port.OK
    }
}
