package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Shell command superuser: runs a command as root through su. */
class ShellCommandSuperuserBlock(private val shell: ShellHost, private val storageRoot: () -> String) : BlockDefinition {
    override val typeId = "apps.shell_command_superuser"
    override val displayName = "Shell command superuser"
    override val description = "Executes a shell command as superuser (root, through su) and waits until it has " +
        "completed. Unlike Shell command, the command runs in a real shell, so pipes and redirections work. On " +
        "Android 11+ /data/data may be unreadable; try /data_mirror/data_ce/null/0/ instead. Don't run commands that " +
        "shut down or reboot the device."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val notice = "Needs a rooted device. This feature isn't officially supported by Android."
    override val params = listOf(COMMAND, DIRECTORY)
    override val outputs = SHELL_OUTPUTS

    override fun summary(block: Block) = shellSummary(block, "Root shell")

    override suspend fun execute(ctx: BlockContext): Port {
        val command = ctx.text("command")?.trim()?.ifEmpty { null } ?: invalidArgument("Command", "is required")
        val result = try {
            ctx.waitFor { shell.exec(listOf("su", "-c", command), ctx.text("directory") ?: storageRoot()) }
        } catch (e: BlockFailure) {
            if (e.message?.contains("su", ignoreCase = true) == true) throw BlockFailure("No root: su isn't available", "IOException", e)
            throw e
        }
        ctx.shellOutputs(result)
        return Port.OK
    }
}

private val ADB_CONNECTION = listOf(
    ParamSpec("alias", "Keychain alias", ParamType.TEXT,
        help = "Alias of a 2048-bit RSA key in the system keychain (Keychain credentials pick?); default is FlowPilot's own key."),
    ParamSpec("host", "Host or IP address", ParamType.TEXT, help = "Hostname or IP address of the Android device; default is localhost."),
    ParamSpec("port", "Port", ParamType.NUMBER, Value.of(5555), help = "Remote port; default is 5555."),
    ParamSpec("tls", "Security", ParamType.BOOLEAN, Value.FALSE,
        help = "Secure TLS connection (wireless debugging, Android 11+). Not supported by FlowPilot yet; leave off."),
)

private const val ADB_HELP = "The device must accept ADB over TCP/IP (adb tcpip 5555 from a computer, or a ROM " +
    "option). The first connection shows \"Allow USB debugging?\" on the device for FlowPilot's key. Without TLS the " +
    "connection isn't encrypted: don't use it over public networks."

/** Base of the ADB blocks: connects, runs [work] off the engine thread, closes when the fiber stops. */
abstract class AdbBlock(private val adb: AdbHost, private val io: CoroutineDispatcher) : BlockDefinition {
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION

    protected suspend fun <T> session(ctx: BlockContext, work: (AdbClient) -> T): T {
        if (ctx.param("tls").truthy) {
            throw BlockFailure("ADB over TLS (wireless debugging) isn't supported; use ADB over TCP/IP", "UnsupportedOperationException")
        }
        val host = ctx.text("host")?.trim()?.ifEmpty { null } ?: "localhost"
        val port = ctx.number("port", "Port")?.toInt() ?: 5555
        if (port !in 1..65535) invalidArgument("Port", "must be 1 to 65535")
        val key = adb.key(ctx.text("alias")?.trim()?.ifEmpty { null })
        val client = AdbClient(host, port, key)
        return ctx.waitFor {
            coroutineScope {
                val watcher = launch {
                    try {
                        awaitCancellation()
                    } finally {
                        client.close()
                    }
                }
                try {
                    withContext(io) {
                        try {
                            client.connect()
                            work(client)
                        } catch (e: IOException) {
                            throw BlockFailure("ADB: ${e.message ?: e.javaClass.simpleName}", e.javaClass.simpleName, e)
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
}

/** ADB shell command: runs a shell command through ADB on this or another device. */
class AdbShellCommandBlock(adb: AdbHost, io: CoroutineDispatcher = Dispatchers.IO) : AdbBlock(adb, io) {
    override val typeId = "apps.adb_shell_command"
    override val displayName = "ADB shell command"
    override val description = "Executes a shell command through ADB, on this or another Android device, and waits " +
        "until it has completed. Format the command as at a shell prompt (without \"adb shell\"). On this device " +
        "Shell command privileged is faster. $ADB_HELP"
    override val params = listOf(COMMAND) + ADB_CONNECTION
    override val outputs = SHELL_OUTPUTS

    override fun summary(block: Block) = shellSummary(block, "ADB")

    override suspend fun execute(ctx: BlockContext): Port {
        val command = ctx.text("command")?.trim()?.ifEmpty { null } ?: invalidArgument("Command", "is required")
        val result = session(ctx) { it.shell(command) }
        ctx.shellOutputs(ShellResult(result.exitCode, result.output, result.error))
        return Port.OK
    }
}

/** ADB protocol set: lets adbd listen on USB or TCP/IP. */
class AdbProtocolSetBlock(adb: AdbHost, io: CoroutineDispatcher = Dispatchers.IO) : AdbBlock(adb, io) {
    override val typeId = "apps.adb_protocol_set"
    override val displayName = "ADB protocol set"
    override val description = "Sets the protocol the ADB daemon of a device listens on for connections; the fiber " +
        "pauses until it begins restarting. FlowPilot can only connect to devices already listening on TCP/IP. $ADB_HELP"
    override val params = listOf(
        ParamSpec("protocol", "Protocol", ParamType.CHOICE, Value.Text("usb"),
            choices = listOf(Choice("usb", "USB"), Choice("tcpip", "TCP/IP")), help = "Protocol to listen on; default is USB."),
        ParamSpec("tcpPort", "TCP/IP port", ParamType.NUMBER, Value.of(5555), help = "Port for TCP/IP; default is 5555."),
    ) + ADB_CONNECTION

    override fun summary(block: Block) = block.paramText("protocol")?.let { "ADB protocol $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val protocol = ctx.text("protocol")?.trim()?.ifEmpty { null } ?: "usb"
        val service = when (protocol) {
            "usb" -> "usb:"
            "tcpip" -> {
                val tcp = ctx.number("tcpPort", "TCP/IP port")?.toInt() ?: 5555
                if (tcp !in 1..65535) invalidArgument("TCP/IP port", "must be 1 to 65535")
                "tcpip:$tcp"
            }
            else -> invalidArgument("Protocol", "unknown '$protocol'")
        }
        val answer = session(ctx) { it.service(service) }
        if (answer.isNotBlank()) ctx.log("ADB: ${answer.trim()}")
        return Port.OK
    }
}

internal fun adbBlocks(shells: ShellHosts, adb: AdbHost, storageRoot: () -> String, io: CoroutineDispatcher): List<BlockDefinition> = listOf(
    ShellCommandSuperuserBlock(shells.shell, storageRoot),
    AdbShellCommandBlock(adb, io),
    AdbProtocolSetBlock(adb, io),
)
