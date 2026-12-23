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
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.nio.file.FileSystems
import java.nio.file.Paths

private fun BlockContext.ftpText(id: String) = text(id)?.trim()?.ifEmpty { null }

/** Connection arguments shared by all FTP blocks (RESEARCH §48). */
private val FTP_CONNECTION = listOf(
    ParamSpec("host", "Host or IP address", ParamType.TEXT, help = "Hostname or IP address of the FTP server."),
    ParamSpec("port", "Port", ParamType.NUMBER, help = "Remote port; default is 21, or 990 for FTPS implicit."),
    ParamSpec("account", "Log in account", ParamType.TEXT,
        help = "Name of a generic credentials account (Account generic add) to log in with; default is anonymous.", picker = ParamPicker.ACCOUNT),
    ParamSpec("encoding", "Control encoding", ParamType.TEXT, help = "Charset of the commands and names; default is UTF-8.", picker = ParamPicker.CHARSET),
    ParamSpec("security", "Connection security", ParamType.CHOICE, Value.Text(FtpSecurity.NONE.id),
        choices = FtpSecurity.entries.map { Choice(it.id, it.label) }, help = "Whether to use a secure TLS connection (FTPS)."),
    ParamSpec("insecure", "Certificate", ParamType.BOOLEAN, Value.FALSE,
        help = "Trust insecure, self-signed certificates; ignored without FTPS."),
    ParamSpec("protection", "Data channel protection", ParamType.CHOICE, Value.Text("clear"),
        choices = listOf(Choice("clear", "Clear"), Choice("private", "Private")),
        help = "Protection level of transfers (PROT); ignored without FTPS. Default is Clear."),
)

private fun remotePath(help: String) = ParamSpec("remotePath", "Remote path", ParamType.TEXT, help = help)

/** Base of the FTP blocks: connects, runs [work] off the engine thread, and closes when the fiber stops. */
abstract class FtpBlock(protected val hosts: ContentHosts) : BlockDefinition {
    override val category = BlockCategory.FILE_STORAGE
    override val kind = BlockKind.ACTION

    override fun summary(block: Block): String {
        val host = block.paramText("host") ?: return displayName
        return "$displayName $host${block.paramText("remotePath")?.let { " $it" } ?: ""}"
    }

    protected fun server(ctx: BlockContext): FtpServer {
        val host = ctx.ftpText("host") ?: invalidArgument("Host or IP address", "is required")
        val security = ctx.ftpText("security")?.let { FtpSecurity.byId(it) ?: invalidArgument("Connection security", "unknown '$it'") }
            ?: FtpSecurity.NONE
        val port = ctx.number("port", "Port")?.toInt() ?: if (security == FtpSecurity.IMPLICIT) 990 else 21
        if (port !in 1..65535) invalidArgument("Port", "must be 1 to 65535")
        val credentials = ctx.ftpText("account")?.let { name ->
            hosts.credentials.get(name) ?: throw BlockFailure("No generic credentials account '$name'", "IllegalArgumentException")
        }
        val encoding = ctx.ftpText("encoding")?.let {
            runCatching { Charset.forName(it) }.getOrElse { _ -> invalidArgument("Control encoding", "unknown charset '$it'") }
        } ?: Charsets.UTF_8
        val protection = ctx.ftpText("protection") ?: "clear"
        if (protection != "clear" && protection != "private") invalidArgument("Data channel protection", "unknown '$protection'")
        return FtpServer(host, port, credentials, encoding, security, ctx.param("insecure").truthy, protection == "private")
    }

    protected fun remote(ctx: BlockContext): String =
        FtpPaths.normalize(ctx.ftpText("remotePath") ?: invalidArgument("Remote path", "is required"))

    protected suspend fun <T> session(ctx: BlockContext, server: FtpServer, work: (FtpClient) -> T): T {
        val client = FtpClient(server)
        return ctx.waitFor {
            coroutineScope {
                // closing the sockets ends a blocking read when the fiber stops
                val watcher = launch {
                    try {
                        awaitCancellation()
                    } finally {
                        client.close()
                    }
                }
                try {
                    withContext(hosts.io) {
                        try {
                            client.connect()
                            work(client).also { client.quit() }
                        } catch (e: IOException) {
                            throw BlockFailure("FTP: ${e.message ?: e.javaClass.simpleName}", e.javaClass.simpleName, e)
                        } finally {
                            client.close()
                        }
                    }
                } finally {
                    watcher.cancel()
                }
            }
        }
    }

    /** Remote items a path names: itself, or the matches of a glob pattern in its last level. */
    protected fun targets(client: FtpClient, path: String): List<Pair<String, Boolean>> {
        val name = FtpPaths.name(path)
        val parent = FtpPaths.parent(path)
        if (isGlob(name)) {
            val matcher = FileSystems.getDefault().getPathMatcher("glob:$name")
            return client.list(parent).filter { matcher.matches(Paths.get(it.name)) }.sortedBy { it.name }
                .map { FtpPaths.child(parent, it.name) to it.directory }
        }
        if (client.isDirectory(path)) return listOf(path to true)
        val entry = client.list(parent).firstOrNull { it.name == name }
            ?: throw BlockFailure("No such file or directory: $path", "FileNotFoundException")
        return listOf(path to entry.directory)
    }

    protected fun requireLocalAccess() = hosts.storage.checkAccess()
}

/** FTP delete: deletes files or directories on an FTP server. */
class FtpDeleteBlock(hosts: ContentHosts) : FtpBlock(hosts) {
    override val typeId = "file.ftp_delete"
    override val displayName = "FTP delete"
    override val description = "Deletes content on an FTP server. The fiber pauses until it's deleted. The last level " +
        "of the remote path may contain glob patterns."
    override val params = FTP_CONNECTION + listOf(
        remotePath("Remote path of the content to delete."),
        RECURSIVE.copy(help = "Also delete directories and all their content."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val server = server(ctx)
        val path = remote(ctx)
        val recursive = ctx.param("recursive").truthy
        session(ctx, server) { client ->
            for ((target, directory) in targets(client, path)) delete(client, target, directory, recursive)
        }
        return Port.OK
    }

    private fun delete(client: FtpClient, path: String, directory: Boolean, recursive: Boolean) {
        if (!directory) return client.deleteFile(path)
        if (recursive) {
            for (entry in client.list(path)) delete(client, FtpPaths.child(path, entry.name), entry.directory, true)
        }
        client.removeDirectory(path)
    }
}

/** FTP download: downloads files or directories from an FTP server. */
class FtpDownloadBlock(hosts: ContentHosts) : FtpBlock(hosts) {
    override val typeId = "file.ftp_download"
    override val displayName = "FTP download"
    override val description = "Downloads content from an FTP server. The fiber pauses until it's downloaded. The last " +
        "level of the remote path may contain glob patterns."
    override val params = FTP_CONNECTION + listOf(
        remotePath("Remote path of the content to download."),
        ParamSpec("localPath", "Local path", ParamType.TEXT, picker = ParamPicker.FILE_FOLDER, help = "Local path to place the downloaded content."),
        RECURSIVE.copy(help = "Also download directories and all their content."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val server = server(ctx)
        val path = remote(ctx)
        requireLocalAccess()
        val local = hosts.storage.resolve(ctx.requiredPath("localPath", "Local path"))
        val recursive = ctx.param("recursive").truthy
        session(ctx, server) { client ->
            val items = targets(client, path)
            val several = items.size > 1 || isGlob(FtpPaths.name(path))
            for ((remote, directory) in items) {
                download(client, remote, directory, targetFor(File(FtpPaths.name(remote)), local, several), recursive)
            }
        }
        return Port.OK
    }

    private fun download(client: FtpClient, remote: String, directory: Boolean, target: File, recursive: Boolean) {
        if (directory) {
            if (!recursive) throw BlockFailure("$remote is a directory, enable Recursive", "IOException")
            if (!target.isDirectory && !target.mkdirs()) throw IOException("Can't create directory ${target.path}")
            for (entry in client.list(remote)) download(client, FtpPaths.child(remote, entry.name), entry.directory, File(target, entry.name), true)
            return
        }
        target.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw IOException("Can't create directory ${it.path}") }
        val temp = File(target.parentFile, ".${target.name}.part")
        try {
            temp.outputStream().use { client.retrieve(remote, it) }
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) throw IOException("Can't write ${target.path}")
        } finally {
            temp.delete()
        }
    }
}

/** FTP list: lists the content of a directory on an FTP server. */
class FtpListBlock(hosts: ContentHosts) : FtpBlock(hosts) {
    override val typeId = "file.ftp_list"
    override val displayName = "FTP list"
    override val description = "Lists content on an FTP server. The fiber pauses until it's listed. The last level " +
        "of the remote path may contain glob patterns."
    override val params = FTP_CONNECTION + listOf(
        remotePath("Remote path of the directory to list."),
        ParamSpec("modifiedSince", "Modified since", ParamType.NUMBER,
            help = "Only include content modified after this time (Unix seconds)."),
        CONTENT_TYPES,
    )
    override val outputs = listOf(OutputSpec("filenames", "Filenames", "Array of the paths of the matching content."))

    override suspend fun execute(ctx: BlockContext): Port {
        val server = server(ctx)
        val path = remote(ctx)
        val since = ctx.number("modifiedSince", "Modified since")?.let { (it * 1000).toLong() }
        val types = ctx.choiceIds("contentType")
        val names = session(ctx, server) { client ->
            val name = FtpPaths.name(path)
            val (dir, entries) = if (isGlob(name)) {
                val matcher = FileSystems.getDefault().getPathMatcher("glob:$name")
                FtpPaths.parent(path) to client.list(FtpPaths.parent(path)).filter { matcher.matches(Paths.get(it.name)) }
            } else {
                path to client.list(path)
            }
            entries.filter { e ->
                (types.isEmpty() || (if (e.directory) "directories" else "files") in types) &&
                    (since == null || (e.modified ?: Long.MAX_VALUE) > since)
            }.sortedBy { it.name }.map { FtpPaths.child(dir, it.name) }
        }
        ctx.setOutput("filenames", Value.Arr(names.mapTo(ArrayList()) { Value.of(it) }))
        return Port.OK
    }
}

/** FTP make directory: creates a directory and its parents on an FTP server. */
class FtpMakeDirectoryBlock(hosts: ContentHosts) : FtpBlock(hosts) {
    override val typeId = "file.ftp_make_directory"
    override val displayName = "FTP make directory"
    override val description = "Creates a directory on an FTP server, with any missing parent directories. The fiber " +
        "pauses until it's created."
    override val params = FTP_CONNECTION + listOf(remotePath("Remote path of the directory to create."))

    override suspend fun execute(ctx: BlockContext): Port {
        val server = server(ctx)
        val path = remote(ctx)
        session(ctx, server) { client -> makeDirectories(client, path) }
        return Port.OK
    }

    companion object {
        internal fun makeDirectories(client: FtpClient, path: String) {
            if (path == "." || path == "/" || client.isDirectory(path)) return
            makeDirectories(client, FtpPaths.parent(path))
            client.makeDirectory(path)
        }
    }
}

/** FTP upload: uploads files or directories to an FTP server. */
class FtpUploadBlock(hosts: ContentHosts) : FtpBlock(hosts) {
    override val typeId = "file.ftp_upload"
    override val displayName = "FTP upload"
    override val description = "Uploads content to an FTP server. The fiber pauses until it's uploaded. The last level " +
        "of the local path may contain glob patterns. Content goes into the remote path if it is a directory, or if " +
        "there are several items."
    override val params = FTP_CONNECTION + listOf(
        ParamSpec("localPath", "Local path", ParamType.TEXT, help = "Local path of the content to upload.", picker = ParamPicker.PATH),
        remotePath("Remote path to place the uploaded content."),
        RECURSIVE.copy(help = "Also upload directories and all their content."),
    )

    override fun summary(block: Block): String {
        val host = block.paramText("host") ?: return displayName
        return "$displayName ${block.paramText("localPath") ?: ""} → $host".replace("  ", " ")
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val server = server(ctx)
        val path = remote(ctx)
        requireLocalAccess()
        val local = hosts.storage.resolve(ctx.requiredPath("localPath", "Local path"))
        val recursive = ctx.param("recursive").truthy
        val trailingSlash = ctx.ftpText("remotePath")?.endsWith("/") == true
        val sources = hosts.fileIo {
            expandGlob(local).also { if (!isGlob(local.name) && !local.exists()) notFound(local) }
        }
        session(ctx, server) { client ->
            val several = sources.size > 1 || isGlob(local.name)
            val intoDirectory = several || trailingSlash || client.isDirectory(path)
            if (several) FtpMakeDirectoryBlock.makeDirectories(client, path)
            for (source in sources) {
                upload(client, source, if (intoDirectory) FtpPaths.child(path, source.name) else path, recursive)
            }
        }
        return Port.OK
    }

    private fun upload(client: FtpClient, source: File, remote: String, recursive: Boolean) {
        if (source.isDirectory) {
            if (!recursive) throw BlockFailure("${source.path} is a directory, enable Recursive", "IOException")
            FtpMakeDirectoryBlock.makeDirectories(client, remote)
            source.listFiles().orEmpty().sortedBy { it.name }.forEach { upload(client, it, FtpPaths.child(remote, it.name), true) }
            return
        }
        source.inputStream().use { client.store(remote, it) }
    }
}

internal fun ftpBlocks(content: ContentHosts): List<BlockDefinition> = listOf(
    FtpDeleteBlock(content),
    FtpDownloadBlock(content),
    FtpListBlock(content),
    FtpMakeDirectoryBlock(content),
    FtpUploadBlock(content),
)
