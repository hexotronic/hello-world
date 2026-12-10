package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import java.io.File
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Paths

/**
 * Path based operations on Google Drive like the File blocks: paths start at "My Drive", the last
 * level may be a glob pattern, folders are copied with Recursive. Listings are cached per instance,
 * so use one instance per block execution.
 */
class DriveSync(private val api: DriveApi) {
    private val listings = HashMap<String, MutableList<DriveItem>>()

    private suspend fun children(folderId: String): MutableList<DriveItem> =
        listings[folderId] ?: api.children(folderId).toMutableList().also { listings[folderId] = it }

    /** The item at [path], or null; "" is My Drive. */
    suspend fun find(path: String): DriveItem? {
        var item = ROOT
        for (segment in segments(path)) {
            if (!item.folder) return null
            item = children(item.id).firstOrNull { it.name == segment } ?: return null
        }
        return item
    }

    /** The folder at [path], created with its parents if missing. */
    suspend fun ensureFolder(path: String): DriveItem {
        var item = ROOT
        for (segment in segments(path)) {
            val list = children(item.id)
            val existing = list.firstOrNull { it.name == segment }
            item = when {
                existing == null -> api.createFolder(item.id, segment).also { list += it }
                existing.folder -> existing
                else -> throw BlockFailure("Google Drive: ${existing.name} is a file, not a folder", "IOException")
            }
        }
        return item
    }

    /** Items a path names (glob patterns in the last level) with their paths. */
    suspend fun expand(path: String): List<Pair<String, DriveItem>> {
        val parts = segments(path)
        val last = parts.lastOrNull() ?: return listOf("" to ROOT)
        val parentPath = parts.dropLast(1).joinToString("/")
        if (!isGlob(last)) return listOfNotNull(find(path)?.let { join(parentPath, last) to it })
        val parent = find(parentPath)?.takeIf { it.folder } ?: return emptyList()
        val matcher = FileSystems.getDefault().getPathMatcher("glob:$last")
        return children(parent.id).filter { matcher.matches(Paths.get(it.name)) }.sortedBy { it.name }.map { join(parentPath, it.name) to it }
    }

    suspend fun upload(sources: List<File>, several: Boolean, remotePath: String, recursive: Boolean, update: Boolean) {
        val existing = find(remotePath)
        if (several || existing?.folder == true || segments(remotePath).isEmpty()) {
            val folder = ensureFolder(remotePath)
            sources.forEach { uploadItem(it, folder.id, it.name, recursive, update) }
        } else {
            val parts = segments(remotePath)
            val parent = ensureFolder(parts.dropLast(1).joinToString("/"))
            sources.forEach { uploadItem(it, parent.id, parts.last(), recursive, update) }
        }
    }

    private suspend fun uploadItem(file: File, parentId: String, name: String, recursive: Boolean, update: Boolean) {
        val list = children(parentId)
        val existing = list.firstOrNull { it.name == name }
        if (file.isDirectory) {
            if (!recursive) throw BlockFailure("${file.path} is a directory, enable Recursive", "IOException")
            val folder = when {
                existing == null -> api.createFolder(parentId, name).also { list += it }
                existing.folder -> existing
                else -> throw BlockFailure("Google Drive: $name is a file, not a folder", "IOException")
            }
            file.listFiles().orEmpty().sortedBy { it.name }.forEach { uploadItem(it, folder.id, it.name, true, update) }
        } else {
            if (existing?.folder == true) throw BlockFailure("Google Drive: $name is a folder", "IOException")
            if (update && existing != null && existing.modifiedMillis >= file.lastModified()) return
            val item = api.upload(parentId, name, file, existing?.id)
            list.removeAll { it.id == item.id }
            list += item
        }
    }

    suspend fun download(remotePath: String, local: File, recursive: Boolean, update: Boolean) {
        val items = expand(remotePath)
        val several = isGlob(segments(remotePath).lastOrNull().orEmpty())
        if (!several && items.isEmpty()) notFoundOnDrive(remotePath)
        if (several && !local.isDirectory && !local.mkdirs()) throw IOException("Can't create directory ${local.path}")
        items.forEach { (_, item) -> downloadItem(item, targetFor(File(item.name), local, several), recursive, update) }
    }

    private suspend fun downloadItem(item: DriveItem, target: File, recursive: Boolean, update: Boolean) {
        if (item.folder) {
            if (!recursive) throw BlockFailure("Google Drive: ${item.name} is a folder, enable Recursive", "IOException")
            if (!target.isDirectory && !target.mkdirs()) throw IOException("Can't create directory ${target.path}")
            children(item.id).forEach { downloadItem(it, File(target, it.name), true, update) }
        } else {
            if (update && target.isFile && target.lastModified() >= item.modifiedMillis) return
            target.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw IOException("Can't create directory ${it.path}") }
            api.download(item, target)
            if (item.modifiedMillis > 0) target.setLastModified(item.modifiedMillis)
        }
    }

    /** Paths of the content of a folder (or the matches of a glob pattern). */
    suspend fun list(remotePath: String, sinceMillis: Long?, types: Set<String>, recursive: Boolean): List<String> {
        val top = if (isGlob(segments(remotePath).lastOrNull().orEmpty())) {
            expand(remotePath)
        } else {
            val folder = find(remotePath) ?: notFoundOnDrive(remotePath)
            if (!folder.folder) throw BlockFailure("Google Drive: $remotePath is a file, not a folder", "IOException")
            val base = segments(remotePath).joinToString("/")
            children(folder.id).sortedBy { it.name }.map { join(base, it.name) to it }
        }
        val all = ArrayList<Pair<String, DriveItem>>()
        suspend fun add(path: String, item: DriveItem) {
            all += path to item
            if (recursive && item.folder) children(item.id).sortedBy { it.name }.forEach { add(join(path, it.name), it) }
        }
        top.forEach { (path, item) -> add(path, item) }
        return all.filter { (_, item) ->
            (types.isEmpty() || (if (item.folder) "directories" else "files") in types) &&
                (sinceMillis == null || item.modifiedMillis > sinceMillis)
        }.map { it.first }
    }

    suspend fun delete(remotePath: String, recursive: Boolean, trash: Boolean) {
        val items = expand(remotePath)
        if (!isGlob(segments(remotePath).lastOrNull().orEmpty()) && items.isEmpty()) notFoundOnDrive(remotePath)
        for ((path, item) in items) {
            if (item === ROOT) throw BlockFailure("Google Drive: My Drive can't be deleted", "IOException")
            if (item.folder && !recursive && children(item.id).isNotEmpty()) {
                throw BlockFailure("Google Drive: $path is a folder that isn't empty, enable Recursive", "IOException")
            }
            api.delete(item.id, trash)
        }
    }

    companion object {
        val ROOT = DriveItem("root", "", folder = true, size = 0, modifiedMillis = 0)

        fun segments(path: String) = path.split('/').filter { it.isNotEmpty() && it != "." }

        private fun join(base: String, name: String) = if (base.isEmpty()) name else "$base/$name"

        fun notFoundOnDrive(path: String): Nothing = throw BlockFailure("Google Drive: no such file or folder: $path", "FileNotFoundException")
    }
}

internal val GOOGLE_ACCOUNT = ParamSpec("account", "Google account", ParamType.TEXT,
    help = "E-mail address of a Google account connected in Settings → Accounts; default is the only connected one.")

internal val REMOTE_PATH = ParamSpec("remotePath", "Remote path", ParamType.TEXT)

/** Base of the Google Drive blocks. */
abstract class DriveBlock(protected val hosts: ContentHosts) : BlockDefinition {
    override val category = BlockCategory.FILE_STORAGE
    override val kind = BlockKind.ACTION

    override fun summary(block: Block) = block.paramText("remotePath")?.let { "$displayName $it" } ?: displayName

    protected suspend fun drive(ctx: BlockContext) = DriveSync(hosts.drive.api(ctx.text("account")?.trim()?.takeIf { it.isNotEmpty() }))

    protected fun remote(ctx: BlockContext): String = ctx.text("remotePath")?.trim().orEmpty()

    protected fun local(ctx: BlockContext): File {
        hosts.storage.checkAccess()
        return hosts.storage.resolve(ctx.requiredPath("localPath", "Local path"))
    }
}

/** Google Drive upload: uploads files or folders to Google Drive. */
class DriveUploadBlock(hosts: ContentHosts) : DriveBlock(hosts) {
    override val typeId = "file.gdrive_upload"
    override val displayName = "Google Drive upload"
    override val description = "Uploads content to Google Drive. The fiber pauses until it's uploaded. The last level " +
        "of the local path may contain glob patterns. Existing files of the same name are replaced."
    override val permissions = listOf(ContentPermissions.allFiles)
    override val params = listOf(
        GOOGLE_ACCOUNT,
        ParamSpec("localPath", "Local path", ParamType.TEXT, help = "Local path of the content to upload."),
        REMOTE_PATH.copy(help = "Where to place it on Google Drive: into it if it's a folder, else as this name; default is My Drive."),
        RECURSIVE,
        ParamSpec("update", "Update", ParamType.BOOLEAN, Value.FALSE, help = "Only upload files that are newer than on Google Drive."),
    )

    override fun summary(block: Block) = block.paramText("localPath")?.let { "Upload $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val local = local(ctx)
        val sources = hosts.fileIo { expandGlob(local) }
        if (!isGlob(local.name) && !local.exists()) notFound(local)
        drive(ctx).upload(sources, isGlob(local.name), remote(ctx), ctx.param("recursive").truthy, ctx.param("update").truthy)
        return Port.OK
    }
}

/** Google Drive download: downloads files or folders from Google Drive. */
class DriveDownloadBlock(hosts: ContentHosts) : DriveBlock(hosts) {
    override val typeId = "file.gdrive_download"
    override val displayName = "Google Drive download"
    override val description = "Downloads content from Google Drive. The fiber pauses until it's downloaded. The last " +
        "level of the remote path may contain glob patterns. Google Docs, Sheets and Slides can't be downloaded."
    override val permissions = listOf(ContentPermissions.allFiles)
    override val params = listOf(
        GOOGLE_ACCOUNT,
        REMOTE_PATH.copy(help = "Remote path of the content to download."),
        ParamSpec("localPath", "Local path", ParamType.TEXT, help = "Where to place it: into it if it's a directory, else as this name."),
        RECURSIVE,
        ParamSpec("update", "Update", ParamType.BOOLEAN, Value.FALSE, help = "Only download files that are newer than the local ones."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val remote = remote(ctx).takeIf { it.isNotEmpty() } ?: invalidArgument("Remote path", "is required")
        drive(ctx).download(remote, local(ctx), ctx.param("recursive").truthy, ctx.param("update").truthy)
        return Port.OK
    }
}

/** Google Drive list: paths of the content of a Google Drive folder. */
class DriveListBlock(hosts: ContentHosts) : DriveBlock(hosts) {
    override val typeId = "file.gdrive_list"
    override val displayName = "Google Drive list"
    override val description = "Lists content on Google Drive. The fiber pauses until it's listed. The last level of " +
        "the remote path may contain glob patterns."
    override val params = listOf(
        GOOGLE_ACCOUNT,
        REMOTE_PATH.copy(help = "Remote folder to list; default is My Drive."),
        ParamSpec("modifiedSince", "Modified since", ParamType.NUMBER, help = "Only include content modified after this time (Unix seconds)."),
        CONTENT_TYPES,
        RECURSIVE.copy(help = "Also list subfolders and all their content."),
    )
    override val outputs = listOf(OutputSpec("filenames", "Filenames", "Array of the matching remote paths."))

    override suspend fun execute(ctx: BlockContext): Port {
        val since = ctx.number("modifiedSince", "Modified since")?.let { (it * 1000).toLong() }
        val paths = drive(ctx).list(remote(ctx), since, ctx.choiceIds("contentType"), ctx.param("recursive").truthy)
        ctx.setOutput("filenames", Value.Arr(paths.mapTo(ArrayList()) { Value.of(it) }))
        return Port.OK
    }
}

/** Google Drive delete: deletes (or trashes) content on Google Drive. */
class DriveDeleteBlock(hosts: ContentHosts) : DriveBlock(hosts) {
    override val typeId = "file.gdrive_delete"
    override val displayName = "Google Drive delete"
    override val description = "Deletes content on Google Drive. The fiber pauses until it's deleted. The last level " +
        "of the remote path may contain glob patterns."
    override val params = listOf(
        GOOGLE_ACCOUNT,
        REMOTE_PATH.copy(help = "Remote path of the content to delete."),
        RECURSIVE.copy(help = "Also delete folders and all their content."),
        ParamSpec("trash", "Trash", ParamType.BOOLEAN, Value.FALSE, help = "Move to the trash instead of deleting permanently."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val remote = remote(ctx).takeIf { it.isNotEmpty() } ?: invalidArgument("Remote path", "is required")
        drive(ctx).delete(remote, ctx.param("recursive").truthy, ctx.param("trash").truthy)
        return Port.OK
    }
}

/** Google Drive file exists?: checks a remote path; outputs type, size and modification time. */
class DriveFileExistsBlock(hosts: ContentHosts) : DriveBlock(hosts) {
    override val typeId = "file.gdrive_file_exists"
    override val displayName = "Google Drive file exists?"
    override val description = "Checks if a file or folder exists on Google Drive."
    override val kind = BlockKind.DECISION
    override val params = listOf(GOOGLE_ACCOUNT, REMOTE_PATH.copy(help = "Remote path to check."))
    override val outputs = listOf(
        OutputSpec("type", "Type", "1 for a file, 2 for a folder."),
        OutputSpec("size", "Size", "File size in bytes."),
        OutputSpec("lastModified", "Last modified", "Unix time (seconds) of the last change."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val item = drive(ctx).find(remote(ctx)) ?: return Port.NO
        ctx.setOutput("type", Value.of(if (item.folder) 2 else 1))
        ctx.setOutput("size", Value.of(item.size))
        ctx.setOutput("lastModified", Value.of(item.modifiedMillis / 1000.0))
        return Port.YES
    }
}

/** Google Drive make directory: creates a folder and its parents. */
class DriveMakeDirectoryBlock(hosts: ContentHosts) : DriveBlock(hosts) {
    override val typeId = "file.gdrive_make_directory"
    override val displayName = "Google Drive make directory"
    override val description = "Creates a folder on Google Drive, with its parent folders. The fiber pauses until " +
        "it's created."
    override val params = listOf(GOOGLE_ACCOUNT, REMOTE_PATH.copy(help = "Remote path of the folder to create."))

    override suspend fun execute(ctx: BlockContext): Port {
        val remote = remote(ctx).takeIf { it.isNotEmpty() } ?: invalidArgument("Remote path", "is required")
        drive(ctx).ensureFolder(remote)
        return Port.OK
    }
}
