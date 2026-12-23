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
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import java.io.File

private const val UNOFFICIAL = "Needs the privileged service. This feature isn't officially supported by " +
    "Android and may not work on all devices."

private suspend fun BlockContext.privilegedRun(privileged: PrivilegedHost, command: List<String>): ShellResult {
    val state = privileged.state()
    if (state != PrivilegedState.READY) throw PrivilegedPermissions.unavailable(state)
    return waitFor { privileged.exec(command) }
}

/** Power modes of Display power mode set (SurfaceControl.POWER_MODE_*, RESEARCH §52). */
enum class DisplayPowerMode(val id: String, val label: String, val mode: Int) {
    OFF("off", "Off", 0),
    DOZE("doze", "Doze", 1),
    ON("on", "On", 2),
    DOZE_SUSPEND("doze_suspend", "Doze suspend", 3),
    ON_SUSPEND("on_suspend", "On suspend", 4),
}

/** Display power mode set: sets the power mode of a physical display. */
class DisplayPowerModeSetBlock(private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "battery.display_power_mode_set"
    override val displayName = "Display power mode set"
    override val description = "Sets the power mode of a physical display, e.g. to turn it off for a while; the device " +
        "keeps running. Low level: the system may behave oddly, and turning the screen on while locked likely fails " +
        "(use Device keep awake). Careful: a flow that keeps turning the display off locks you out; turn off Run on " +
        "system startup while testing."
    override val category = BlockCategory.BATTERY_POWER
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val notice = UNOFFICIAL
    override val params = listOf(
        ParamSpec("mode", "Power mode", ParamType.CHOICE, Value.Text(DisplayPowerMode.ON.id),
            choices = DisplayPowerMode.entries.map { Choice(it.id, it.label) }, help = "Mode to set; default is On."),
        ParamSpec("displayId", "Display id", ParamType.NUMBER,
            help = "Id of the display (see Display query); default is the primary display."),
    )

    override fun summary(block: Block) = block.paramText("mode")?.let { "Display power $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val id = ctx.text("mode")?.trim()?.ifEmpty { null } ?: DisplayPowerMode.ON.id
        val mode = DisplayPowerMode.entries.firstOrNull { it.id == id } ?: invalidArgument("Power mode", "unknown '$id'")
        val display = ctx.number("displayId", "Display id")?.toLong()
        val state = privileged.state()
        if (state != PrivilegedState.READY) throw PrivilegedPermissions.unavailable(state)
        ctx.waitFor { privileged.system(PrivilegedSysOp.DISPLAY_POWER, display?.toString().orEmpty(), mode.mode) }
        return Port.OK
    }
}

/** sysfs paths and parsing of the CPU speed blocks. */
object CpuFreq {
    fun dir(cpu: Int) = "/sys/devices/system/cpu/cpu$cpu/cpufreq"

    /** Number of CPUs in a "present" list like "0-3,6". */
    fun count(present: String): Int = present.trim().split(',').filter { it.isNotBlank() }.sumOf { part ->
        val bounds = part.split('-').mapNotNull { it.trim().toIntOrNull() }
        if (bounds.size == 2) bounds[1] - bounds[0] + 1 else 1
    }

    /** CPU numbers of a "present" list. */
    fun cpus(present: String): List<Int> = present.trim().split(',').filter { it.isNotBlank() }.flatMap { part ->
        val bounds = part.split('-').mapNotNull { it.trim().toIntOrNull() }
        if (bounds.size == 2) (bounds[0]..bounds[1]).toList() else bounds
    }

    /**
     * One shell command printing the values, one per line with a marker so missing files stay
     * empty: present, available governors, governor, min, max, userspace speed.
     */
    fun readScript(cpu: Int): String {
        val d = dir(cpu)
        return listOf(
            "/sys/devices/system/cpu/present", "$d/scaling_available_governors", "$d/scaling_governor",
            "$d/scaling_min_freq", "$d/scaling_max_freq", "$d/scaling_setspeed",
        ).joinToString("; ") { "echo \"#\$(cat $it 2>/dev/null)\"" }
    }

    /** Lines of [readScript]'s output, the marker removed. */
    fun parse(output: String): List<String> =
        output.lines().filter { it.startsWith("#") }.map { it.removePrefix("#").trim() }
}

/** CPU speed get: governor and speeds of a processor. */
class CpuSpeedGetBlock(private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "battery.cpu_speed_get"
    override val displayName = "CPU speed get"
    override val description = "Gets the CPU governor and speeds of a processor (kHz, from the kernel's cpufreq)."
    override val category = BlockCategory.BATTERY_POWER
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val notice = UNOFFICIAL
    override val params = listOf(ParamSpec("cpu", "Processor", ParamType.NUMBER, Value.of(0), help = "CPU to read; default is 0."))
    override val outputs = listOf(
        OutputSpec("count", "Current level", "Number of CPUs present."),
        OutputSpec("governors", "Available governors", "Array of the governors of the processor."),
        OutputSpec("governor", "Current governor", "Governor the processor uses."),
        OutputSpec("min", "Current minimum speed", "Minimum speed (kHz)."),
        OutputSpec("max", "Current maximum speed", "Maximum speed (kHz)."),
        OutputSpec("userspace", "Current userspace speed", "Speed set for the Userspace governor (kHz)."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val cpu = ctx.number("cpu", "Processor")?.toInt() ?: 0
        if (cpu < 0) invalidArgument("Processor", "must not be negative")
        val result = ctx.privilegedRun(privileged, listOf("sh", "-c", CpuFreq.readScript(cpu)))
        val values = CpuFreq.parse(result.output)
        if (values.size < 6) throw BlockFailure("CPU speed get failed: ${result.error.trim()}", "IOException")
        val (present, governors, governor, min, max, userspace) = Sextuple(values)
        if (governor.isEmpty() && min.isEmpty()) throw BlockFailure("No cpufreq for CPU $cpu", "FileNotFoundException")
        fun number(text: String) = text.toLongOrNull()?.let { Value.of(it) } ?: Value.Null
        ctx.setOutput("count", Value.of(CpuFreq.count(present)))
        ctx.setOutput("governors", Value.Arr(governors.split(Regex("\\s+")).filter { it.isNotEmpty() }.mapTo(ArrayList()) { Value.of(it) }))
        ctx.setOutput("governor", Value.of(governor.ifEmpty { null }))
        ctx.setOutput("min", number(min))
        ctx.setOutput("max", number(max))
        ctx.setOutput("userspace", number(userspace))
        return Port.OK
    }

    private class Sextuple(private val v: List<String>) {
        operator fun component1() = v[0]
        operator fun component2() = v[1]
        operator fun component3() = v[2]
        operator fun component4() = v[3]
        operator fun component5() = v[4]
        operator fun component6() = v[5]
    }
}

/** CPU speed set: governor and speeds of one or all processors. */
class CpuSpeedSetBlock(private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "battery.cpu_speed_set"
    override val displayName = "CPU speed set"
    override val description = "Sets the CPU governor and speeds (kHz) of a processor, or of all. Writing cpufreq " +
        "usually needs root; the shell (ADB) user is refused on most devices."
    override val category = BlockCategory.BATTERY_POWER
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val notice = UNOFFICIAL
    override val params = listOf(
        ParamSpec("cpu", "Processor", ParamType.NUMBER, help = "CPU to set; default is all CPUs."),
        ParamSpec("governor", "Governor", ParamType.TEXT, help = "Governor to use, e.g. schedutil, performance, powersave."),
        ParamSpec("min", "Minimum speed", ParamType.NUMBER, help = "Minimum speed (kHz)."),
        ParamSpec("max", "Maximum speed", ParamType.NUMBER, help = "Maximum speed (kHz)."),
        ParamSpec("userspace", "Userspace speed", ParamType.NUMBER, help = "Speed for the Userspace governor (kHz)."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val cpu = ctx.number("cpu", "Processor")?.toInt()
        val governor = ctx.text("governor")?.trim()?.ifEmpty { null }
        if (governor != null && !governor.matches(Regex("[A-Za-z0-9_-]+"))) invalidArgument("Governor", "invalid name '$governor'")
        val values = listOfNotNull(
            governor?.let { "scaling_governor" to it },
            ctx.number("min", "Minimum speed")?.toLong()?.let { "scaling_min_freq" to it.toString() },
            ctx.number("max", "Maximum speed")?.toLong()?.let { "scaling_max_freq" to it.toString() },
            ctx.number("userspace", "Userspace speed")?.toLong()?.let { "scaling_setspeed" to it.toString() },
        )
        if (values.isEmpty()) return Port.OK
        val cpus = if (cpu != null) {
            listOf(cpu)
        } else {
            val present = ctx.privilegedRun(privileged, listOf("cat", "/sys/devices/system/cpu/present")).output
            CpuFreq.cpus(present).ifEmpty { listOf(0) }
        }
        val script = cpus.flatMap { c -> values.map { (file, value) -> "echo $value > ${CpuFreq.dir(c)}/$file" } }.joinToString(" && ")
        val result = ctx.privilegedRun(privileged, listOf("sh", "-c", script))
        if (result.exitCode != 0) {
            throw BlockFailure("CPU speed set failed: ${(result.error.ifBlank { result.output }).trim().ifEmpty { "refused (root needed?)" }}", "SecurityException")
        }
        return Port.OK
    }
}

/** Media store remove: hides a directory's media from Gallery and music apps. */
class MediaStoreRemoveBlock(private val media: MediaHost, private val storage: StorageHost) : BlockDefinition {
    override val typeId = "media.media_store_remove"
    override val displayName = "Media store remove"
    override val description = "Removes the files of a directory (with subdirectories) from the media store, so they don't " +
        "show up in Gallery and music apps; the files stay. FlowPilot puts a .nomedia file into the directory and " +
        "rescans it. A single file can't be removed without deleting it on Android 10+, give its directory."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val permissions = listOf(ContentPermissions.allFiles)
    override val params = listOf(ParamSpec("path", "Path", ParamType.TEXT, help = "Directory to remove recursively from the media store.", picker = ParamPicker.FOLDER))

    override fun summary(block: Block) = block.paramText("path")?.let { "Remove $it from media store" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val path = ctx.text("path")?.trim()?.ifEmpty { null } ?: invalidArgument("Path", "is required")
        storage.checkAccess()
        val root = storage.resolve(path)
        if (!root.exists()) throw BlockFailure("No such file or directory: ${root.path}", "FileNotFoundException")
        if (!root.isDirectory) {
            throw BlockFailure("Android can't remove a single file from the media store without deleting it; give its directory", "UnsupportedOperationException")
        }
        val marker = File(root, ".nomedia")
        if (!marker.exists() && !marker.createNewFile()) throw BlockFailure("Can't create ${marker.path}", "IOException")
        val files = root.walkTopDown().filter { it.isFile && it.name != ".nomedia" }.toList()
        if (files.isNotEmpty()) ctx.waitFor { media.scanMedia(files) }
        return Port.OK
    }
}

internal fun powerExtraBlocks(shells: ShellHosts, media: MediaHost, storage: StorageHost): List<BlockDefinition> = listOf(
    DisplayPowerModeSetBlock(shells.privileged),
    CpuSpeedGetBlock(shells.privileged),
    CpuSpeedSetBlock(shells.privileged),
    MediaStoreRemoveBlock(media, storage),
)
