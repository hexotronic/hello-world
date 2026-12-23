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
import app.flowpilot.engine.ProceedMode
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import java.nio.charset.Charset
import java.nio.file.FileSystems
import java.nio.file.Paths
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun BlockContext.optText(id: String) = text(id)?.trim()?.ifEmpty { null }

private fun paths(values: List<String>) = Value.Arr(values.mapTo(ArrayList()) { Value.of(it) })

private val ZIP_FILE = ParamSpec("zipFile", "Source zip file", ParamType.TEXT, help = "Path of an existing zip file.", picker = ParamPicker.FILE)
private val SOURCE_IN_ZIP = ParamSpec("sourcePath", "Source path in zip", ParamType.TEXT,
    help = "Path inside the archive; the last level may be a glob pattern. Default is the zip root directory.")

/** Zip compress: compresses files and directories into a zip file. */
class ZipCompressBlock(hosts: ContentHosts) : FileBlock(hosts) {
    override val typeId = "file.zip_compress"
    override val displayName = "Zip compress"
    override val description = "Compresses content into a zip file. The fiber pauses until it's done. The last level " +
        "of the source path may contain glob patterns."
    override val params = listOf(
        ParamSpec("zipFile", "Destination zip file", ParamType.TEXT, picker = ParamPicker.FILE_FOLDER, help = "Path of a new or an existing zip file."),
        ParamSpec("sourcePath", "Source path", ParamType.TEXT, help = "Path of the content to compress.", picker = ParamPicker.PATH),
        ParamSpec("targetPath", "Destination folder in zip", ParamType.TEXT,
            help = "Directory inside the archive for the content; default is the zip root directory."),
        RECURSIVE.copy(help = "Also compress directories and all their content."),
        ParamSpec("update", "Update", ParamType.BOOLEAN, Value.FALSE,
            help = "Add to an existing archive instead of overwriting it."),
        ParamSpec("compressionMethod", "Compression method", ParamType.CHOICE, Value.Text(ZipMethod.NORMAL.id),
            choices = ZipMethod.entries.map { Choice(it.id, it.label) }, help = "Compression of files; default is Deflated normal."),
    )

    override fun summary(block: Block) = block.paramText("zipFile")?.let { "Zip compress $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val zip = file(ctx, "zipFile", "Destination zip file")
        val source = hosts.storage.resolve(ctx.requiredPath("sourcePath", "Source path"))
        val method = ctx.optText("compressionMethod")?.let { id ->
            ZipMethod.entries.firstOrNull { it.id == id } ?: invalidArgument("Compression method", "unknown '$id'")
        } ?: ZipMethod.NORMAL
        val recursive = ctx.param("recursive").truthy
        val update = ctx.param("update").truthy
        val folder = ctx.optText("targetPath")
        hosts.fileIo {
            val sources = expandGlob(source)
            if (!isGlob(source.name) && !source.exists()) notFound(source)
            ZipTools.compress(zip, sources, folder, recursive, update, method)
        }
        return Port.OK
    }
}

/** Zip extract: extracts content of a zip file into a directory. */
class ZipExtractBlock(hosts: ContentHosts) : FileBlock(hosts) {
    override val typeId = "file.zip_extract"
    override val displayName = "Zip extract"
    override val description = "Extracts content from a zip file into a directory. The fiber pauses until it's done. " +
        "The last level of the source path may contain glob patterns. Content keeps its path below the directory of " +
        "the source path."
    override val params = listOf(
        ZIP_FILE,
        SOURCE_IN_ZIP,
        ParamSpec("targetPath", "Destination path", ParamType.TEXT, picker = ParamPicker.FOLDER, help = "Directory to place the extracted content in."),
        RECURSIVE.copy(default = Value.TRUE, help = "Also extract directories and all their content."),
    )

    override fun summary(block: Block) = block.paramText("zipFile")?.let { "Zip extract $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val zip = file(ctx, "zipFile", "Source zip file")
        val target = hosts.storage.resolve(ctx.requiredPath("targetPath", "Destination path"))
        val recursive = ctx.param("recursive").let { if (it == Value.Null) true else it.truthy }
        val source = ctx.optText("sourcePath")
        hosts.fileIo {
            if (!zip.isFile) notFound(zip)
            ZipTools.extract(zip, source, target, recursive)
        }
        return Port.OK
    }
}

/** Zip list: lists content of a zip file. */
class ZipListBlock(hosts: ContentHosts) : FileBlock(hosts) {
    override val typeId = "file.zip_list"
    override val displayName = "Zip list"
    override val description = "Lists content of a zip file. The fiber pauses until it's listed. The last level of " +
        "the path may contain glob patterns."
    override val params = listOf(
        ZIP_FILE,
        SOURCE_IN_ZIP,
        ParamSpec("modifiedSince", "Modified since", ParamType.NUMBER,
            help = "Only include content modified after this time (Unix seconds)."),
        CONTENT_TYPES,
        RECURSIVE.copy(help = "Also list subdirectories and all their content."),
    )
    override val outputs = listOf(OutputSpec("filenames", "Filenames", "Array of the matching paths inside the archive."))

    override fun summary(block: Block) = block.paramText("zipFile")?.let { "Zip list $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val zip = file(ctx, "zipFile", "Source zip file")
        val since = ctx.number("modifiedSince", "Modified since")
        val types = ctx.choiceIds("contentType")
        val recursive = ctx.param("recursive").truthy
        val source = ctx.optText("sourcePath")
        val names = hosts.fileIo {
            if (!zip.isFile) notFound(zip)
            ZipTools.list(zip, source, recursive, types.toSet(), since?.let { (it * 1000).toLong() })
        }
        ctx.setOutput("filenames", paths(names))
        return Port.OK
    }
}

/** File monitor: waits for an alteration of the file system. */
class FileMonitorBlock(hosts: ContentHosts) : FileBlock(hosts) {
    override val typeId = "file.file_monitor"
    override val displayName = "File monitor"
    override val description = "Waits for an alteration of a file, or of a directory and its direct content. For new " +
        "files in a directory, await Writable file closed rather than File created (the file may still be written), " +
        "and File moved to for files moved in after writing them elsewhere."
    override val params = listOf(
        ParamSpec("path", "Path", ParamType.TEXT, help = "Path of the file or directory to watch.", picker = ParamPicker.PATH),
        ParamSpec("events", "Events", ParamType.CHOICES, choices = EVENTS.map { Choice(it.first, it.second) },
            help = "Events to await; default is all."),
    )
    override val outputs = listOf(
        OutputSpec("path", "Alteration path", "Path of the altered file or directory."),
        OutputSpec("event", "Alteration event", "The event that occurred, as its number (1 accessed … 2048 path moved)."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val path = file(ctx)
        val chosen = ctx.choiceIds("events")
        val mask = if (chosen.isEmpty()) EVENTS.sumOf { it.third } else EVENTS.filter { it.first in chosen }.sumOf { it.third }
        if (!path.exists()) notFound(path)
        val alteration = ctx.waitFor { hosts.storage.awaitAlteration(path, mask) }
        ctx.setOutput("path", Value.of(alteration.path))
        ctx.setOutput("event", Value.of(alteration.event))
        return Port.OK
    }

    companion object {
        /** Id, label and bit of each event (labels after Automate's where known, RESEARCH §47). */
        val EVENTS = listOf(
            Triple("access", "File accessed", FileEvents.ACCESS),
            Triple("modify", "File modified", FileEvents.MODIFY),
            Triple("attrib", "Attributes changed", FileEvents.ATTRIB),
            Triple("close_write", "Writable file closed", FileEvents.CLOSE_WRITE),
            Triple("close_nowrite", "Read-only file closed", FileEvents.CLOSE_NOWRITE),
            Triple("open", "File opened", FileEvents.OPEN),
            Triple("moved_from", "File moved from", FileEvents.MOVED_FROM),
            Triple("moved_to", "File moved to", FileEvents.MOVED_TO),
            Triple("create", "File created", FileEvents.CREATE),
            Triple("delete", "File deleted", FileEvents.DELETE),
            Triple("delete_self", "Watched path deleted", FileEvents.DELETE_SELF),
            Triple("move_self", "Watched path moved", FileEvents.MOVE_SELF),
        )
    }
}

private val WRITABLE = ParamSpec("writable", "Writable", ParamType.BOOLEAN, Value.FALSE,
    help = "Only count storage media that isn't read-only.")

/** Storage media list: mounting points of the mounted storage volumes. */
class StorageMediaListBlock(private val hosts: ContentHosts) : BlockDefinition {
    override val typeId = "file.storage_media_list"
    override val displayName = "Storage media list"
    override val description = "Lists the mounted storage media (SD cards, USB drives …) by their mounting point, the " +
        "root path of each volume. The primary external storage comes first."
    override val category = BlockCategory.FILE_STORAGE
    override val kind = BlockKind.ACTION
    override val params = listOf(WRITABLE.copy(help = "Only include media that isn't read-only."))
    override val outputs = listOf(OutputSpec("paths", "Mounting point paths", "Array of the root path of each volume."))

    override suspend fun execute(ctx: BlockContext): Port {
        val writable = ctx.param("writable").truthy
        val list = hosts.storage.volumes().filter { it.mounted && (!writable || it.writable) }.map { it.path }
        ctx.setOutput("paths", paths(list))
        return Port.OK
    }
}

/** Storage media mounted?: whether a storage volume is available. */
class StorageMediaMountedBlock(private val hosts: ContentHosts) : BlockDefinition {
    private val whenChanged = ProceedMode("when_changed", "When changed", "Pause until the volume was mounted or unmounted.")

    override val typeId = "file.storage_media_mounted"
    override val displayName = "Storage media mounted?"
    override val description = "Checks if the storage volume at a mounting point (e.g. an SD card or USB drive) is " +
        "mounted (YES) or not (NO). The path may contain glob patterns, \"*\" matches any volume."
    override val category = BlockCategory.FILE_STORAGE
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, whenChanged)
    override val params = listOf(
        ParamSpec("path", "Mounting point path", ParamType.TEXT,
            help = "Path of the storage volume, may contain glob patterns; default is the primary external storage."),
        WRITABLE.copy(help = "Only count the volume as mounted if it isn't read-only."),
    )
    override val outputs = listOf(OutputSpec("path", "Mounting point path", "Path of the matching storage volume."))

    override fun summary(block: Block) = block.paramText("path")?.let { "Storage media mounted $it" } ?: displayName

    private fun match(pattern: String?, writable: Boolean): StorageVolume? {
        val volumes = hosts.storage.volumes()
        val candidates = if (pattern == null) {
            volumes.filter { it.path == hosts.storage.root.path }.ifEmpty { volumes.take(1) }
        } else {
            val glob = pattern.trimEnd('/').ifEmpty { "/" }
            when {
                glob == "*" -> volumes
                isGlob(glob) -> {
                    val matcher = FileSystems.getDefault().getPathMatcher("glob:$glob")
                    volumes.filter { matcher.matches(Paths.get(it.path.trimEnd('/'))) }
                }
                else -> volumes.filter { it.path.trimEnd('/') == glob }
            }
        }
        return candidates.firstOrNull { it.mounted && (!writable || it.writable) }
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val pattern = ctx.optText("path")
        val writable = ctx.param("writable").truthy
        var found = match(pattern, writable)
        if (ctx.proceed == whenChanged.id) {
            val initial = found != null
            ctx.waitFor {
                while (true) {
                    hosts.storage.awaitVolumeChange()
                    found = match(pattern, writable)
                    if ((found != null) != initial) break
                }
            }
        }
        val volume = found
        ctx.setOutput("path", Value.of(volume?.path))
        return if (volume != null) Port.YES else Port.NO
    }
}

/** File APK extract: the manifest of an Android package as text. */
class FileApkExtractBlock(hosts: ContentHosts) : FileBlock(hosts) {
    override val typeId = "file.file_apk_extract"
    override val displayName = "File APK extract"
    override val description = "Extracts the AndroidManifest.xml of an Android package (APK) file as XML text. For " +
        "an installed app, App installed? gives its APK paths, the first is the base APK. Use xmlDecode to parse the " +
        "XML. Resource references appear as @0x… numbers."
    override val params = listOf(ParamSpec("path", "File", ParamType.TEXT, help = "Path of the APK file.", picker = ParamPicker.FILE))
    override val outputs = listOf(OutputSpec("manifest", "Manifest", "AndroidManifest.xml as text."))

    override suspend fun execute(ctx: BlockContext): Port {
        val apk = hosts.storage.resolve(ctx.requiredPath("path", "File"))
        val manifest = hosts.fileIo {
            if (!apk.isFile) notFound(apk)
            try {
                BinaryXml.manifest(apk)
            } catch (e: java.util.zip.ZipException) {
                throw BlockFailure("Not an APK file: ${apk.path}", "ZipException", e)
            } catch (e: IndexOutOfBoundsException) {
                throw BlockFailure("Damaged AndroidManifest.xml in ${apk.path}", "IOException", e)
            }
        }
        ctx.setOutput("manifest", Value.of(manifest))
        return Port.OK
    }
}

/** File multipart extract?: one part of a multipart encoded file. */
class FileMultipartExtractBlock(hosts: ContentHosts) : FileBlock(hosts) {
    override val typeId = "file.file_multipart_extract"
    override val displayName = "File multipart extract?"
    override val description = "Extracts a part of a multipart/* encoded file, e.g. a multipart/form-data request " +
        "saved by HTTP accept: YES if the part is there, otherwise NO. The boundary mark usually comes from the " +
        "Content-Type header, e.g. matches(headers[\"Content-Type\"], \".*;\\\\s*boundary=(['\\\"]?)([^;]+)\\\\1.*\")[2]. " +
        "With a part name, the index counts only the parts of that name."
    override val kind = BlockKind.DECISION
    override val params = listOf(
        ParamSpec("path", "File", ParamType.TEXT, help = "Path of the multipart file.", picker = ParamPicker.FILE),
        ParamSpec("boundary", "Boundary mark", ParamType.TEXT, help = "Mark delimiting the parts (without the leading \"--\")."),
        ParamSpec("name", "Part name", ParamType.TEXT, help = "Name of the form-data part to extract; default is any."),
        ParamSpec("index", "Part index", ParamType.NUMBER, Value.of(0), help = "Index of the part to extract, from 0."),
        ParamSpec("save", "Save part", ParamType.CHOICE, Value.Text("none"), choices = SAVE_CHOICES,
            help = "How to keep the part content; default is don't save."),
        ParamSpec("partPath", "Part content path", ParamType.TEXT, picker = ParamPicker.FILE_FOLDER,
            help = "File or directory for Save to file; default is a file in the Download directory."),
    )
    override val outputs = listOf(
        OutputSpec("content", "Part content", "Content as text, or the path of the saved file."),
        OutputSpec("headers", "Part headers", "Dictionary of the part headers."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val file = file(ctx, "path", "File")
        val boundary = ctx.text("boundary")?.trim()?.removePrefix("--")?.ifEmpty { null } ?: invalidArgument("Boundary mark", "is required")
        val name = ctx.optText("name")
        val index = ctx.number("index", "Part index")?.toInt() ?: 0
        if (index < 0) invalidArgument("Part index", "must not be negative")
        val save = ctx.optText("save") ?: "none"
        if (SAVE_CHOICES.none { it.id == save }) invalidArgument("Save part", "unknown '$save'")
        val partPath = ctx.optText("partPath")
        val result = hosts.fileIo {
            if (!file.isFile) notFound(file)
            val parts = Multipart.parts(file.readBytes(), boundary).filter { name == null || it.name == name }
            val part = parts.getOrNull(index) ?: return@fileIo null
            val content: String? = when (save) {
                "variable" -> String(part.body, part.charset?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8)
                "file" -> {
                    val fallback = part.filename ?: "part_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(ctx.currentTimeMillis()))}"
                    val target = receiveTarget(hosts.storage, partPath, fallback)
                    target.parentFile?.mkdirs()
                    target.writeBytes(part.body)
                    target.path
                }
                else -> null
            }
            content to part.headers
        } ?: return Port.NO
        ctx.setOutput("content", Value.of(result.first))
        ctx.setOutput("headers", Value.Dict(LinkedHashMap(result.second.mapValues { Value.Text(it.value) })))
        return Port.YES
    }
}

internal fun storageBlocks(content: ContentHosts): List<BlockDefinition> = listOf(
    ZipCompressBlock(content),
    ZipExtractBlock(content),
    ZipListBlock(content),
    FileMonitorBlock(content),
    StorageMediaListBlock(content),
    StorageMediaMountedBlock(content),
    FileApkExtractBlock(content),
    FileMultipartExtractBlock(content),
)
