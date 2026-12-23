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
import app.flowpilot.engine.PermissionSpec
import app.flowpilot.engine.ProceedMode
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.toText
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.IllegalCharsetNameException
import java.nio.charset.UnsupportedCharsetException
import java.nio.file.FileSystems
import java.nio.file.Paths
import java.util.Base64

/** Permissions of the package 4 blocks; the app maps them to privileges. */
object ContentPermissions {
    const val ALL_FILES = "android.permission.MANAGE_EXTERNAL_STORAGE"
    const val WRITE_SETTINGS = "android.permission.WRITE_SETTINGS"
    const val NOTIFICATION_POLICY = "android.permission.ACCESS_NOTIFICATION_POLICY"

    internal val allFiles = PermissionSpec(ALL_FILES, "access all files")
    internal val writeSettings = PermissionSpec(WRITE_SETTINGS, "modify system settings")
    internal val notificationPolicy = PermissionSpec(NOTIFICATION_POLICY, "access Do Not Disturb")
}

/** True if the last level of a path is a glob pattern (`*`, `?`, `[…]`, `{…}`). */
internal fun isGlob(name: String) = name.any { it in "*?[{" }

/** The file a path argument names; relative paths start at the primary external storage. */
internal fun StorageHost.resolve(path: String): File = File(path).let { if (it.isAbsolute) it else File(root, path) }

/** Files a path names: itself, or the matches of a glob pattern in its last level (sorted by name). */
internal fun expandGlob(file: File): List<File> {
    if (!isGlob(file.name)) return listOf(file)
    val dir = file.parentFile ?: return emptyList()
    val matcher = FileSystems.getDefault().getPathMatcher("glob:${file.name}")
    return dir.listFiles().orEmpty().filter { matcher.matches(Paths.get(it.name)) }.sortedBy { it.name }
}

/** Path argument, required. */
internal fun BlockContext.requiredPath(id: String, label: String): String =
    text(id)?.trim()?.takeIf { it.isNotEmpty() } ?: invalidArgument(label, "is required")

internal fun notFound(file: File): Nothing = throw BlockFailure("No such file or directory: ${file.path}", "FileNotFoundException")

/** Runs blocking file I/O off the engine thread, turning I/O errors into block failures. */
internal suspend fun <T> ContentHosts.fileIo(block: () -> T): T = withContext(io) {
    try {
        block()
    } catch (e: IOException) {
        throw BlockFailure(e.message ?: e.toString(), e.javaClass.simpleName, e)
    } catch (e: SecurityException) {
        throw BlockFailure(e.message ?: "Access denied", "SecurityException", e)
    }
}

/** Charset argument; null = [default]. */
internal fun BlockContext.charset(default: Charset?): Charset? {
    val name = text("charset")?.trim()?.takeIf { it.isNotEmpty() } ?: return default
    return try {
        Charset.forName(name)
    } catch (_: IllegalCharsetNameException) {
        invalidArgument("Charset", "unknown charset '$name'")
    } catch (_: UnsupportedCharsetException) {
        invalidArgument("Charset", "unsupported charset '$name'")
    }
}

/** Text from bytes with automatic charset detection: byte order mark, then UTF-8, else ISO-8859-1 (RESEARCH §16.3). */
internal fun decodeAuto(bytes: ByteArray): String {
    fun bom(vararg b: Int) = bytes.size >= b.size && b.indices.all { bytes[it] == b[it].toByte() }
    return when {
        bom(0xEF, 0xBB, 0xBF) -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        bom(0xFE, 0xFF) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        bom(0xFF, 0xFE) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        else -> try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            String(bytes, Charsets.ISO_8859_1)
        }
    }
}

/** Copies [source] (file or, with [recursive], directory) to [target]; with [update] only newer files. */
internal fun copyTree(source: File, target: File, recursive: Boolean, update: Boolean) {
    if (source.isDirectory) {
        if (!recursive) throw BlockFailure("${source.path} is a directory, enable Recursive", "IOException")
        if (!target.isDirectory && !target.mkdirs()) throw IOException("Can't create directory ${target.path}")
        source.listFiles().orEmpty().forEach { copyTree(it, File(target, it.name), true, update) }
    } else {
        if (update && target.isFile && target.lastModified() >= source.lastModified()) return
        target.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw IOException("Can't create directory ${it.path}") }
        source.copyTo(target, overwrite = true)
        target.setLastModified(source.lastModified())
    }
}

/** Target of one source: inside [dest] if it is a directory or there are several sources, else [dest] itself. */
internal fun targetFor(source: File, dest: File, several: Boolean): File =
    if (several || dest.isDirectory) File(dest, source.name) else dest

/** Base of the File & storage blocks: checks the storage privilege. */
abstract class FileBlock(protected val hosts: ContentHosts) : BlockDefinition {
    override val category = BlockCategory.FILE_STORAGE
    override val kind = BlockKind.ACTION
    override val permissions = listOf(ContentPermissions.allFiles)

    override fun summary(block: Block) = block.paramText("path")?.let { "$displayName $it" } ?: displayName

    protected fun file(ctx: BlockContext, id: String = "path", label: String = "Path"): File {
        hosts.storage.checkAccess()
        return hosts.storage.resolve(ctx.requiredPath(id, label))
    }
}

internal val RECURSIVE = ParamSpec("recursive", "Recursive", ParamType.BOOLEAN, Value.FALSE,
    help = "Also handle directories and all their content.")

/** File delete: deletes files or directories; the last path level may be a glob pattern. */
class FileDeleteBlock(hosts: ContentHosts) : FileBlock(hosts) {
    override val typeId = "file.delete"
    override val displayName = "File delete"
    override val description = "Deletes content on the external storage. The fiber pauses until it's deleted. " +
        "The last level of the path may contain glob patterns, e.g. *.jpg."
    override val params = listOf(ParamSpec("path", "Path", ParamType.TEXT, help = "Path to delete.", picker = ParamPicker.PATH), RECURSIVE)

    override suspend fun execute(ctx: BlockContext): Port {
        val path = file(ctx)
        val recursive = ctx.param("recursive").truthy
        hosts.fileIo {
            val files = expandGlob(path)
            if (!isGlob(path.name) && !path.exists()) notFound(path)
            for (f in files) {
                val ok = if (f.isDirectory) {
                    if (!recursive && f.list().orEmpty().isNotEmpty()) {
                        throw BlockFailure("${f.path} is a directory that isn't empty, enable Recursive", "IOException")
                    }
                    f.deleteRecursively()
                } else {
                    f.delete()
                }
                if (!ok) throw IOException("Can't delete ${f.path}")
            }
        }
        return Port.OK
    }
}

/** File copy: copies files or directories; the last source level may be a glob pattern. */
class FileCopyBlock(hosts: ContentHosts) : FileBlock(hosts) {
    override val typeId = "file.copy"
    override val displayName = "File copy"
    override val description = "Copies content on the external storage. The fiber pauses until it's copied. " +
        "The last level of the source path may contain glob patterns."
    override val params = listOf(
        ParamSpec("path", "Source path", ParamType.TEXT, help = "Path of the content to copy.", picker = ParamPicker.PATH),
        ParamSpec("destination", "Destination path", ParamType.TEXT, picker = ParamPicker.FILE_FOLDER,
            help = "Where the content is placed: into it if it's a directory, else as this name."),
        RECURSIVE,
        ParamSpec("update", "Update", ParamType.BOOLEAN, Value.FALSE, help = "Only copy files that are newer than the destination."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val source = file(ctx, "path", "Source path")
        val dest = file(ctx, "destination", "Destination path")
        val recursive = ctx.param("recursive").truthy
        val update = ctx.param("update").truthy
        hosts.fileIo {
            val sources = expandGlob(source)
            if (!isGlob(source.name) && !source.exists()) notFound(source)
            val several = isGlob(source.name)
            if (several && !dest.isDirectory && !dest.mkdirs()) throw IOException("Can't create directory ${dest.path}")
            sources.forEach { copyTree(it, targetFor(it, dest, several), recursive, update) }
        }
        return Port.OK
    }
}

/** File move: moves files or directories; the last source level may be a glob pattern. */
class FileMoveBlock(hosts: ContentHosts) : FileBlock(hosts) {
    override val typeId = "file.move"
    override val displayName = "File move"
    override val description = "Moves content on the external storage. The fiber pauses until it's moved. " +
        "The last level of the source path may contain glob patterns. Use File copy to keep the source."
    override val params = listOf(
        ParamSpec("path", "Source path", ParamType.TEXT, help = "Path of the content to move.", picker = ParamPicker.PATH),
        ParamSpec("destination", "Destination path", ParamType.TEXT, picker = ParamPicker.FILE_FOLDER,
            help = "Where the content is placed: into it if it's a directory, else as this name."),
        RECURSIVE,
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val source = file(ctx, "path", "Source path")
        val dest = file(ctx, "destination", "Destination path")
        val recursive = ctx.param("recursive").truthy
        hosts.fileIo {
            val sources = expandGlob(source)
            if (!isGlob(source.name) && !source.exists()) notFound(source)
            val several = isGlob(source.name)
            if (several && !dest.isDirectory && !dest.mkdirs()) throw IOException("Can't create directory ${dest.path}")
            for (f in sources) {
                val target = targetFor(f, dest, several)
                if (f.isDirectory && !recursive) throw BlockFailure("${f.path} is a directory, enable Recursive", "IOException")
                target.parentFile?.mkdirs()
                if (target.isFile) target.delete()
                if (!f.renameTo(target)) {
                    copyTree(f, target, recursive = true, update = false)
                    if (!f.deleteRecursively()) throw IOException("Can't delete ${f.path} after copying")
                }
            }
        }
        return Port.OK
    }
}

/** File exists?: checks (or awaits) that a path exists; outputs type, size and modification time. */
class FileExistsBlock(hosts: ContentHosts) : FileBlock(hosts) {
    private val whenChanged = ProceedMode("when_changed", "When changed", "Pause until the path was created or deleted.")

    override val typeId = "file.exists"
    override val displayName = "File exists?"
    override val description = "Checks if a file or directory exists on the external storage. With When changed the " +
        "fiber pauses until the path was created or deleted; its parent directory must exist."
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, whenChanged)
    override val params = listOf(ParamSpec("path", "Path", ParamType.TEXT, help = "Path to check.", picker = ParamPicker.PATH))
    override val outputs = listOf(
        OutputSpec("type", "Type", "1 for a file, 2 for a directory."),
        OutputSpec("size", "Size", "File size in bytes."),
        OutputSpec("lastModified", "Last modified", "Unix time (seconds) of the last change."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val path = file(ctx)
        if (ctx.proceed == whenChanged.id) {
            if (path.parentFile?.isDirectory != true) notFound(path.parentFile ?: path)
            val initial = path.exists()
            ctx.waitFor {
                while (path.exists() == initial) hosts.storage.awaitChange(path)
            }
        }
        val exists = hosts.fileIo { path.exists() }
        if (exists) {
            ctx.setOutput("type", Value.of(if (path.isDirectory) 2 else 1))
            ctx.setOutput("size", Value.of(if (path.isDirectory) 0L else path.length()))
            ctx.setOutput("lastModified", Value.of(path.lastModified() / 1000.0))
        }
        return if (exists) Port.YES else Port.NO
    }
}

internal val CONTENT_TYPES = ParamSpec(
    "contentType", "Content type", ParamType.CHOICES,
    choices = listOf(Choice("files", "Files"), Choice("directories", "Directories")),
    help = "Types of content to include; default is all.",
)

/** File list: paths in a directory (or matching a glob pattern), optionally recursive. */
class FileListBlock(hosts: ContentHosts) : FileBlock(hosts) {
    override val typeId = "file.list"
    override val displayName = "File list"
    override val description = "Lists content on the external storage. The fiber pauses until it's listed. " +
        "The last level of the path may contain glob patterns."
    override val params = listOf(
        ParamSpec("path", "Path", ParamType.TEXT, picker = ParamPicker.FOLDER, help = "Path of the directory to list."),
        ParamSpec("modifiedSince", "Modified since", ParamType.NUMBER,
            help = "Only include content modified after this time (Unix seconds)."),
        CONTENT_TYPES,
        RECURSIVE.copy(help = "Also list subdirectories and all their content."),
    )
    override val outputs = listOf(OutputSpec("filenames", "Filenames", "Array of the matching paths."))

    override suspend fun execute(ctx: BlockContext): Port {
        val path = file(ctx)
        val since = ctx.number("modifiedSince", "Modified since")
        val types = ctx.choiceIds("contentType")
        val recursive = ctx.param("recursive").truthy
        val names = hosts.fileIo {
            val top = if (isGlob(path.name)) {
                expandGlob(path)
            } else {
                if (!path.isDirectory) notFound(path)
                path.listFiles().orEmpty().sortedBy { it.name }
            }
            val all = if (recursive) top.flatMap { f -> if (f.isDirectory) f.walkTopDown().toList() else listOf(f) } else top
            all.filter { f ->
                (types.isEmpty() || (if (f.isDirectory) "directories" else "files") in types) &&
                    (since == null || f.lastModified() > since * 1000)
            }.map { it.path }
        }
        ctx.setOutput("filenames", Value.Arr(names.mapTo(ArrayList()) { Value.of(it) }))
        return Port.OK
    }
}

/** File make directory: creates a directory and its parents. */
class FileMakeDirectoryBlock(hosts: ContentHosts) : FileBlock(hosts) {
    override val typeId = "file.make_directory"
    override val displayName = "File make directory"
    override val description = "Creates a directory on the external storage, with its parent directories. " +
        "Does nothing if it already exists."
    override val params = listOf(ParamSpec("path", "Path", ParamType.TEXT, picker = ParamPicker.FILE_FOLDER, help = "Directory path to create."))

    override suspend fun execute(ctx: BlockContext): Port {
        val path = file(ctx)
        hosts.fileIo { if (!path.isDirectory && !path.mkdirs()) throw IOException("Can't create directory ${path.path}") }
        return Port.OK
    }
}

/** File read: loads a text file. */
class FileReadTextBlock(hosts: ContentHosts) : FileBlock(hosts) {
    override val typeId = "file.read_text"
    override val displayName = "File read"
    override val description = "Loads the content of a text file. Large files slow the flow down, since the text is " +
        "stored with the fiber."
    override val params = listOf(
        ParamSpec("path", "File", ParamType.TEXT, help = "Path of the text file.", picker = ParamPicker.FILE),
        ParamSpec("charset", "Charset", ParamType.TEXT, help = "Charset of the file, e.g. UTF-8; default is automatic detection.", picker = ParamPicker.CHARSET),
    )
    override val outputs = listOf(OutputSpec("text", "Text content"))

    override suspend fun execute(ctx: BlockContext): Port {
        val path = file(ctx, "path", "File")
        val charset = ctx.charset(null)
        val text = hosts.fileIo {
            if (!path.isFile) notFound(path)
            val bytes = path.readBytes()
            if (charset == null) decodeAuto(bytes) else String(bytes, charset)
        }
        ctx.setOutput("text", Value.of(text))
        return Port.OK
    }
}

/** File write: writes or appends text (or decoded binary data) to a file. */
class FileWriteBlock(hosts: ContentHosts) : FileBlock(hosts) {
    override val typeId = "file.write"
    override val displayName = "File write"
    override val description = "Writes or appends content to a file. The fiber pauses until it's saved."
    override val params = listOf(
        ParamSpec("content", "Content", ParamType.TEXT, multiline = true, help = "Content written to the file."),
        ParamSpec("path", "File", ParamType.TEXT, picker = ParamPicker.FILE_FOLDER, help = "Path of the destination file."),
        ParamSpec("charset", "Charset", ParamType.TEXT, help = "Charset of the written text; default is UTF-8.", picker = ParamPicker.CHARSET),
        ParamSpec("decode", "Decode", ParamType.CHOICE, Value.Text("none"),
            choices = listOf(Choice("none", "No decoding"), Choice("hex", "Hexadecimal"), Choice("base64", "Base64")),
            help = "Decode content made by hexEncode or base64Encode into binary data, ignoring the charset."),
        ParamSpec("append", "Append", ParamType.BOOLEAN, Value.FALSE, help = "Append to the end of an existing file instead of replacing it."),
    )

    override fun summary(block: Block) = block.paramText("path")?.let { "$displayName $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val path = file(ctx, "path", "File")
        val content = ctx.param("content").let { if (it == Value.Null) "" else it.toText() }
        val bytes = when (val decode = ctx.text("decode") ?: "none") {
            "none" -> content.toByteArray(ctx.charset(Charsets.UTF_8)!!)
            "hex" -> decodeHex(content)
            "base64" -> try {
                Base64.getMimeDecoder().decode(content.replace('-', '+').replace('_', '/'))
            } catch (_: IllegalArgumentException) {
                invalidArgument("Content", "isn't valid Base64")
            }
            else -> invalidArgument("Decode", "unknown decoding '$decode'")
        }
        val append = ctx.param("append").truthy
        hosts.fileIo {
            path.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw IOException("Can't create directory ${it.path}") }
            if (append) path.appendBytes(bytes) else path.writeBytes(bytes)
        }
        return Port.OK
    }

    private fun decodeHex(text: String): ByteArray {
        val clean = text.filterNot { it.isWhitespace() }
        if (clean.length % 2 != 0 || clean.any { Character.digit(it, 16) < 0 }) invalidArgument("Content", "isn't valid hexadecimal")
        return ByteArray(clean.length / 2) { ((Character.digit(clean[2 * it], 16) shl 4) + Character.digit(clean[2 * it + 1], 16)).toByte() }
    }
}

/** File pick?: lets the user choose a file or directory with the system file chooser. */
class FilePickBlock(ui: UiHosts, hosts: ContentHosts) : DialogBlock(ui) {
    private val storage = hosts.storage

    override val typeId = "file.pick"
    override val displayName = "File pick?"
    override val description = "Lets the user choose a file or directory. The fiber pauses until a path was chosen " +
        "(YES), the dialog was cancelled or the timeout expired (NO). Shows a file chooser."
    override val category = BlockCategory.FILE_STORAGE
    override val permissions = listOf(ContentPermissions.allFiles)
    override val params = listOf(
        ParamSpec("contentType", "Content type", ParamType.CHOICE, Value.Text("files"),
            choices = listOf(Choice("files", "Files"), Choice("directories", "Directories")),
            help = "Type of content to choose; default is files."),
        ParamSpec("allowNew", "Allow new", ParamType.BOOLEAN, Value.FALSE,
            help = "Allow input of a new filename. The system chooser creates the (empty) file."),
        ParamSpec("extension", "File extension", ParamType.TEXT, help = "Only show files of this type, e.g. mp4; default is all files."),
        ParamSpec("initialPath", "Initial path", ParamType.TEXT, help = "Path shown first; default is the primary external storage.", picker = ParamPicker.FOLDER),
    ) + DIALOG_TAIL
    override val outputs = listOf(OutputSpec("path", "Picked path"))

    override fun summary(block: Block) = displayName

    override fun request(ctx: BlockContext) = DialogRequest.FilePick(
        title = null,
        directory = ctx.text("contentType") == "directories",
        allowNew = ctx.param("allowNew").truthy,
        extension = ctx.text("extension")?.trim()?.removePrefix(".")?.takeIf { it.isNotEmpty() },
        initialPath = ctx.text("initialPath")?.trim()?.takeIf { it.isNotEmpty() }?.let { storage.resolve(it).path },
    )

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val path = (result as? DialogResult.Picked)?.values?.firstOrNull() ?: return Port.NO
        ctx.setOutput("path", Value.of(path))
        return Port.YES
    }
}

/** Storage space?: YES if more than 10 % of the primary external storage is free. */
class StorageSpaceBlock(hosts: ContentHosts) : BlockDefinition {
    private val storage = hosts.storage
    private val whenChanged = ProceedMode("when_changed", "When changed", "Pause until the free space became low, or okay again.")

    override val typeId = "file.storage_space"
    override val displayName = "Storage space?"
    override val description = "Checks if more than 10% of the storage is free (YES) or less (NO). With When changed " +
        "the fiber pauses until that changes; FlowPilot checks once a minute."
    override val category = BlockCategory.FILE_STORAGE
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, whenChanged)
    override val outputs = listOf(OutputSpec("usable", "Usable space", "Free bytes on the primary external storage."))

    private fun okay(): Boolean = storage.root.let { it.totalSpace == 0L || it.usableSpace * 10 > it.totalSpace }

    override suspend fun execute(ctx: BlockContext): Port {
        if (ctx.proceed == whenChanged.id) {
            val initial = okay()
            ctx.waitFor { while (okay() == initial) delay(60_000) }
        }
        ctx.setOutput("usable", Value.of(storage.root.usableSpace))
        return if (okay()) Port.YES else Port.NO
    }
}
