package app.flowpilot.engine

import app.flowpilot.expression.Value
import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.Port

/** Block categories as in the Automate block picker (RESEARCH.md §3), plus FlowPilot additions. */
enum class BlockCategory(val displayName: String) {
    APPS("Apps"),
    BATTERY_POWER("Battery & power"),
    CAMERA_SOUND("Camera & sound"),
    CONCURRENCY("Concurrency"),
    CONNECTIVITY("Connectivity"),
    CONTENT("Content"),
    DATE_TIME("Date & time"),
    FILE_STORAGE("File & storage"),
    FLOW("Flow"),
    GENERAL("General"),
    INTERFACE("Interface"),
    LOCATION("Location"),
    MESSAGING("Messaging"),
    SENSOR("Sensor"),
    SETTINGS("Settings"),
    TELEPHONY("Telephony"),
}

/** Action blocks have an OK port, decision blocks YES/NO; special blocks define their own ports. */
enum class BlockKind { ACTION, DECISION, SPECIAL }

/** How a field is edited and how a fixed (fx off) value is interpreted. */
enum class ParamType {
    /** Text; fixed values are templates with `{expr}` substitution (E5). */
    TEXT,

    /** Number (fixed values are JSON numbers). */
    NUMBER,

    /** Duration in seconds, fractions allowed (as Automate). */
    DURATION,

    /** Check box; fixed values true/false, or null for tri-state "unchanged". */
    BOOLEAN,

    /** One value out of [ParamSpec.choices]. */
    CHOICE,

    /**
     * Any number of values out of [ParamSpec.choices] (Weekdays, Months, Linkify). Fixed values
     * are a JSON array of choice ids; null (unset) usually means "all" or "none", see the block.
     */
    CHOICES,

    /** Any value; normally given as expression (e.g. the value of Variable set). */
    ANY,

    /**
     * List of variable names (Destructuring assign, Subroutine "Returned variables").
     * Always fixed: a JSON array of names; an empty name skips that position. No fx switch.
     */
    VARIABLES,

    /** Number of another block of type [ParamSpec.blockType] in the same flow. Always fixed. */
    BLOCK,

    /**
     * A motion gesture recorded in the block editor ("Record gesture" button), stored as text
     * ([MotionGesture.encode]). Always fixed.
     */
    GESTURE,
}

data class Choice(val id: String, val label: String, val help: String = "")

/** Where the block editor shows an argument (as in Automate: Options / Variables / Input arguments / Conditions). */
enum class ParamSection {
    OPTIONS,
    INPUT,
    CONDITION,

    /** Own section titled with the argument's label, above the inputs (lists of variables). */
    VARIABLES,
}

/**
 * An input argument.
 * @property default used when the flow does not set the argument; for BOOLEAN a default of
 *   [Value.Null] makes the check box tri-state.
 * @property multiline the editor shows a multi-line text field.
 * @property blockType for [ParamType.BLOCK]: the type id of the blocks that may be chosen.
 * @property suggestions values the editor offers while typing a fixed value (e.g. time zones).
 * @property unit unit of a number, shown in front of the value in the editor (e.g. "lx", "hPa").
 */
data class ParamSpec(
    val id: String,
    val label: String,
    val type: ParamType,
    val default: Value = Value.Null,
    val choices: List<Choice> = emptyList(),
    val help: String = "",
    val section: ParamSection = ParamSection.INPUT,
    val multiline: Boolean = false,
    val blockType: String? = null,
    val suggestions: List<String> = emptyList(),
    val unit: String = "",
    /** A list to pick the value from, opened from the field (video V12). */
    val picker: ParamPicker? = null,
) {
    /** VARIABLES and BLOCK arguments have no expression form. */
    val fixedOnly: Boolean get() = type == ParamType.VARIABLES || type == ParamType.BLOCK || type == ParamType.GESTURE
}

/** Lists the block editor offers inside a text field, e.g. the installed apps for a package (video V12). */
enum class ParamPicker {
    /** Installed apps; the package name goes into the field. */
    PACKAGE,

    /** The cameras of the device; the camera id goes into the field. */
    CAMERA,

    /** A folder of the storage; its path replaces the field. */
    FOLDER,

    /** The folder for a file: like [FOLDER], but a file name already typed stays behind it. */
    FILE_FOLDER,

    /** An existing file; its path goes into the field. */
    FILE,

    /** An existing file or folder. */
    PATH,

    /** Notification channels of FlowPilot; the channel id goes into the field. */
    CHANNEL,

    /** Languages as IETF tag (de-DE). */
    LANGUAGE,

    CHARSET,
    MIME_TYPE,

    /** Phone number of a contact, picked in the contacts app. */
    PHONE,

    /** E-mail address of a contact; added behind the addresses already there. */
    EMAIL,

    /** A system sound; its URI goes into the field. */
    SOUND,

    /** Speech output engines; the package name goes into the field. */
    TTS_ENGINE,

    INPUT_METHOD,

    /** Names of the Wi-Fi networks in range. */
    WIFI,

    /** Calendars of the device; the calendar's URI goes into the field. */
    CALENDAR,

    /** The user's flows; the flow URI goes into the field. */
    FLOW,

    /** The Flow beginnings of the user's flows, for Flow start. */
    FLOW_BEGINNING,

    /** Accounts added by Account generic add; the name goes into the field. */
    ACCOUNT,

    /** The AI models on the phone and on the assistant's server. */
    AI_MODEL,
}

/**
 * Where the block editor shows a variable: [OUTPUT] under "Output variables" (only assigned),
 * [VARIABLE] under "Variable" at the top (read and assigned, e.g. the array of Array add).
 */
enum class OutputSection { VARIABLE, OUTPUT }

data class OutputSpec(
    val id: String,
    val label: String,
    val help: String = "",
    val section: OutputSection = OutputSection.OUTPUT,
)

/** A proceed option; [id] is stored in the flow JSON (`"proceed"`). */
data class ProceedMode(val id: String, val label: String, val help: String = "") {
    companion object {
        val IMMEDIATELY = ProceedMode("immediately", "Immediately", "Proceed at once.")
    }
}

/**
 * A value the block editor shows under "Current values" (Automate: a read-only field that updates
 * live, e.g. the light level of Ambient light?). [value] null = not known (yet), e.g. no sensor;
 * [note] says why.
 */
data class CurrentValue(val label: String, val value: String?, val unit: String = "", val note: String = "") {
    companion object {
        /** A number with two decimals, as Automate shows sensor values ("599.00"). */
        fun number(label: String, value: Double?, unit: String = "") =
            CurrentValue(label, value?.let { String.format(java.util.Locale.ROOT, "%.2f", it) }, unit)

        /** Reads [read] at once and again after every element of [changes]. */
        fun <T> onChange(changes: kotlinx.coroutines.flow.Flow<*>, read: () -> T): kotlinx.coroutines.flow.Flow<T> =
            kotlinx.coroutines.flow.flow {
                emit(read())
                changes.collect { emit(read()) }
            }
    }
}

/**
 * A button in the block editor that fills arguments from a list the user picks from, e.g.
 * "Pick device" of the Bluetooth blocks (video V6).
 */
interface ArgumentPicker {
    /** Button text, e.g. "Pick device". */
    val label: String

    /**
     * The entries to pick from. Called off the main thread; may block. A [BlockFailure] is shown
     * to the user as the reason why nothing can be picked.
     */
    fun options(): List<PickOption>

    /**
     * For an entry with [PickOption.launch]: the arguments to set from the activity's result
     * [data] (a platform Intent), or null when nothing usable came back.
     */
    fun result(option: PickOption, data: Any?): Map<String, Value>? = null
}

/**
 * An entry of an [ArgumentPicker]: picking it sets the arguments in [values] (argument id → fixed
 * value). With [launch] (a platform Intent) the editor first starts that activity for a result,
 * e.g. a plug-in's configuration screen, and adds what [ArgumentPicker.result] makes of it.
 */
data class PickOption(val label: String, val detail: String, val values: Map<String, Value>, val launch: Any? = null)

/** Android permission a block needs; requested only when a flow using the block is started. */
data class PermissionSpec(val permission: String, val rationale: String)

/**
 * A block type. Implementations must be stateless: per-fiber state goes through
 * [BlockContext.state], variables through [BlockContext.setOutput].
 */
interface BlockDefinition {
    /** Stable id stored in flow files, e.g. `flow.fork`. */
    val typeId: String
    val typeVersion: Int get() = 1

    /** English display name, identical to Automate (decision E8). */
    val displayName: String
    val description: String
    val category: BlockCategory
    val kind: BlockKind

    /** False for blocks nothing can lead into (Flow beginning has no IN port). */
    val hasInput: Boolean get() = true

    /** Deprecated blocks stay runnable but are shown struck through in the block picker. */
    val deprecated: Boolean get() = false
    val ports: List<Port>
        get() = when (kind) {
            BlockKind.ACTION -> listOf(Port.OK)
            BlockKind.DECISION -> listOf(Port.YES, Port.NO)
            BlockKind.SPECIAL -> error("Special block $typeId must declare its ports")
        }

    /** Empty = the block always proceeds immediately. The first entry is the default. */
    val proceedModes: List<ProceedMode> get() = emptyList()
    val params: List<ParamSpec> get() = emptyList()
    val outputs: List<OutputSpec> get() = emptyList()
    val permissions: List<PermissionSpec> get() = emptyList()

    /** Short text shown inside the block in the flowchart. */
    fun summary(block: Block): String = displayName

    /** "Current values" section of the block editor, e.g. the Flow URI of a Flow beginning. */
    fun currentValues(flow: Flow, block: Block): List<Pair<String, String>> = emptyList()

    /**
     * Values the block editor shows live under "Current values" while it is open (sensor
     * readings, the current ringer mode …); every emission replaces the previous list. [block]
     * carries the arguments as currently edited. Collected off the main thread; null = none.
     */
    fun liveValues(block: Block): kotlinx.coroutines.flow.Flow<List<CurrentValue>>? = null

    /**
     * Power the block's sensor draws while in continuous use, in mA, as the device reports it;
     * the block editor shows it as a notice. Null = no sensor or not on this device.
     */
    fun powerUsage(): Double? = null

    /**
     * Warning the block editor shows on top (Automate shows a yellow banner for blocks that use
     * features Android doesn't officially support, video V6). Null = none.
     */
    val notice: String? get() = null

    /** Button that fills arguments from a list, e.g. "Pick device"; null = none. */
    val argumentPicker: ArgumentPicker? get() = null

    /** Runs the block and returns the port to continue with. Throw [BlockFailure] on failure. */
    suspend fun execute(ctx: BlockContext): Port
}

/** A block failure; [type] becomes the "Failure type" output of Failure catch. */
open class BlockFailure(message: String, val type: String = "Failure", cause: Throwable? = null) :
    Exception(message, cause)
