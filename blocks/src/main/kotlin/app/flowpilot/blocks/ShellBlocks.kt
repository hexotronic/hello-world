package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamPicker
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.model.Block
import app.flowpilot.model.Port

internal val COMMAND = ParamSpec("command", "Command", ParamType.TEXT,
    help = "Command to execute, with its arguments. It isn't run by a shell: for pipes or redirection " +
        "use sh -c \"…\". Quote file names with cliEncode.")

internal val DIRECTORY = ParamSpec("directory", "Working directory", ParamType.TEXT, picker = ParamPicker.FOLDER,
    help = "Directory to execute the command in; default is the external storage.")

internal val SHELL_OUTPUTS = listOf(
    OutputSpec("output", "Standard output text"),
    OutputSpec("error", "Standard error text"),
    OutputSpec("exitCode", "Exit code", "Usually 0 if the command succeeded."),
)

private fun BlockContext.commandLine(): List<String> {
    val words = CommandLine.split(text("command").orEmpty())
    if (words.isEmpty()) invalidArgument("Command", "missing")
    return words
}

internal fun BlockContext.shellOutputs(result: ShellResult) {
    setOutput("output", Value.Text(result.output))
    setOutput("error", Value.Text(result.error))
    setOutput("exitCode", Value.of(result.exitCode))
}

internal fun shellSummary(block: Block, name: String) =
    block.paramText("command")?.let { "$name: ${it.take(40)}" } ?: name

/** Shell command: runs a program as FlowPilot's own user. */
class ShellCommandBlock(private val shell: ShellHost, private val storageRoot: () -> String) : BlockDefinition {
    override val typeId = "apps.shell_command"
    override val displayName = "Shell command"
    override val description = "Executes a shell command and waits until it has completed."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val params = listOf(COMMAND, DIRECTORY)
    override val outputs = SHELL_OUTPUTS

    override fun summary(block: Block) = shellSummary(block, "Shell")

    override suspend fun execute(ctx: BlockContext): Port {
        val command = ctx.commandLine()
        val result = ctx.waitFor { shell.exec(command, ctx.text("directory") ?: storageRoot()) }
        ctx.shellOutputs(result)
        return Port.OK
    }
}

/** Shell command privileged: runs a program as the shell (ADB) or root user through Shizuku. */
class ShellCommandPrivilegedBlock(private val privileged: PrivilegedHost, private val storageRoot: () -> String) : BlockDefinition {
    override val typeId = "apps.shell_command_privileged"
    override val displayName = "Shell command privileged"
    override val description = "Executes a shell command as the user that started the privileged service " +
        "(Settings → Privileges): the shell (ADB) user, or root. Waits until the command has completed. " +
        "Don't run commands that shut down or reboot the device."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val params = listOf(COMMAND, DIRECTORY)
    override val outputs = SHELL_OUTPUTS
    override val notice = "Needs the privileged service. This feature isn't officially supported by Android."

    override fun summary(block: Block) = shellSummary(block, "Privileged shell")

    override suspend fun execute(ctx: BlockContext): Port {
        val command = ctx.commandLine()
        val state = privileged.state()
        if (state != PrivilegedState.READY) throw PrivilegedPermissions.unavailable(state)
        val result = ctx.waitFor { privileged.exec(command, ctx.text("directory") ?: storageRoot()) }
        ctx.shellOutputs(result)
        return Port.OK
    }
}
