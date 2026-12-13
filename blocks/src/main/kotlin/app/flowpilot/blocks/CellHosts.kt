package app.flowpilot.blocks

import app.flowpilot.expression.Value
import app.flowpilot.expression.toText
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** Connection of a nearby cell to the device (CellInfo.CONNECTION_*). */
enum class CellConnection(val id: String, val label: String, val code: Int) {
    NONE("none", "Not connected", 0),
    PRIMARY("primary", "Primary serving", 1),
    SECONDARY("secondary", "Secondary serving", 2),
    UNKNOWN("unknown", "Unknown", Int.MAX_VALUE),
    ;

    companion object {
        fun of(code: Int?): CellConnection = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

/** A nearby cell: [cell] in the cell format of [CellFormat], signal in dBm. */
data class CellTower(val cell: String, val dbm: Int?, val connection: CellConnection)

/**
 * The text form of cells (RESEARCH §41): network, then hexadecimal properties separated by
 * colons, e.g. `lte:ca:ca:427` (TAC:CI:PCI). Unknown properties stay empty.
 */
object CellFormat {
    /** Properties per network type, in order. */
    val NETWORKS = linkedMapOf(
        "cdma" to listOf("SID", "NID", "BID"),
        "gsm" to listOf("LAC", "RNC", "CID"),
        "lte" to listOf("TAC", "CI", "PCI"),
        "wcdma" to listOf("LAC", "CID"),
        "umts" to listOf("PSC"),
        "tdscdma" to listOf("LAC", "CID"),
        "nr" to listOf("NCI"),
    )

    /** The cell text of [network] with [properties]; null properties are left empty. */
    fun format(network: String, vararg properties: Long?): String =
        (listOf(network) + properties.map { p -> p?.takeIf { it >= 0 }?.let { java.lang.Long.toHexString(it) }.orEmpty() })
            .joinToString(":").trimEnd(':')

    /** Network and properties of [cell] (lower case, without leading zeros); null if it isn't a cell. */
    fun parse(cell: String): Pair<String, List<String>>? {
        val parts = cell.trim().lowercase().split(':')
        val network = parts.first()
        val names = NETWORKS[network] ?: return null
        val props = parts.drop(1)
        if (props.size > names.size) return null
        if (props.any { it.isNotEmpty() && !Regex("[0-9a-f]+").matches(it) }) return null
        return network to props.map { it.trimStart('0').ifEmpty { if (it.isEmpty()) "" else "0" } }
    }

    /** True if [nearby] is the cell [wanted] names: same network, and equal where [wanted] gives a property. */
    fun matches(wanted: String, nearby: String): Boolean {
        val (wNet, wProps) = parse(wanted) ?: return false
        val (nNet, nProps) = parse(nearby) ?: return false
        if (wNet != nNet) return false
        return wProps.withIndex().all { (i, p) -> p.isEmpty() || p == nProps.getOrNull(i) }
    }

    /**
     * The cells of a block argument: one cell, comma separated cells, an array of cells or a
     * dictionary whose keys are cells.
     */
    fun cellsOf(value: Value): List<String> = when (value) {
        Value.Null -> emptyList()
        is Value.Arr -> value.items.map { it.toText().trim() }
        is Value.Dict -> value.entries.keys.map { it.trim() }
        else -> value.toText().split(',').map { it.trim() }
    }.filter { it.isNotEmpty() }
}

/** Mobile service state (ServiceState.STATE_*). */
enum class MobileServiceState(val id: String, val label: String, val code: Int) {
    IN_SERVICE("in_service", "In service", 0),
    OUT_OF_SERVICE("out_of_service", "Out of service", 1),
    EMERGENCY_ONLY("emergency_only", "Emergency calls only", 2),
    POWER_OFF("power_off", "Radio off", 3),
    ;

    companion object {
        fun of(code: Int): MobileServiceState? = entries.firstOrNull { it.code == code }
        fun byId(id: String) = entries.firstOrNull { it.id == id }
    }
}

/** Preferred mobile network modes: AOSP RILConstants.NETWORK_MODE_* (RESEARCH §41). */
enum class PreferredNetwork(val code: Int, val label: String) {
    WCDMA_PREF(0, "WCDMA preferred (GSM/WCDMA)"),
    GSM_ONLY(1, "GSM only"),
    WCDMA_ONLY(2, "WCDMA only"),
    GSM_UMTS(3, "GSM/WCDMA auto"),
    CDMA(4, "CDMA/EvDo auto"),
    CDMA_NO_EVDO(5, "CDMA only"),
    EVDO_NO_CDMA(6, "EvDo only"),
    GLOBAL(7, "Global (GSM/WCDMA/CDMA/EvDo)"),
    LTE_CDMA_EVDO(8, "LTE/CDMA/EvDo"),
    LTE_GSM_WCDMA(9, "LTE/GSM/WCDMA"),
    LTE_CDMA_EVDO_GSM_WCDMA(10, "LTE/CDMA/EvDo/GSM/WCDMA"),
    LTE_ONLY(11, "LTE only"),
    LTE_WCDMA(12, "LTE/WCDMA"),
    TDSCDMA_ONLY(13, "TD-SCDMA only"),
    TDSCDMA_WCDMA(14, "TD-SCDMA/WCDMA"),
    LTE_TDSCDMA(15, "LTE/TD-SCDMA"),
    TDSCDMA_GSM(16, "TD-SCDMA/GSM"),
    LTE_TDSCDMA_GSM(17, "LTE/TD-SCDMA/GSM"),
    TDSCDMA_GSM_WCDMA(18, "TD-SCDMA/GSM/WCDMA"),
    LTE_TDSCDMA_WCDMA(19, "LTE/TD-SCDMA/WCDMA"),
    LTE_TDSCDMA_GSM_WCDMA(20, "LTE/TD-SCDMA/GSM/WCDMA"),
    TDSCDMA_CDMA_EVDO_GSM_WCDMA(21, "TD-SCDMA/CDMA/EvDo/GSM/WCDMA"),
    LTE_TDSCDMA_CDMA_EVDO_GSM_WCDMA(22, "LTE/TD-SCDMA/CDMA/EvDo/GSM/WCDMA"),
    NR_ONLY(23, "5G (NR) only"),
    NR_LTE(24, "5G/LTE"),
    NR_LTE_CDMA_EVDO(25, "5G/LTE/CDMA/EvDo"),
    NR_LTE_GSM_WCDMA(26, "5G/LTE/GSM/WCDMA"),
    NR_LTE_CDMA_EVDO_GSM_WCDMA(27, "5G/LTE/CDMA/EvDo/GSM/WCDMA"),
    NR_LTE_WCDMA(28, "5G/LTE/WCDMA"),
    NR_LTE_TDSCDMA(29, "5G/LTE/TD-SCDMA"),
    NR_LTE_TDSCDMA_GSM(30, "5G/LTE/TD-SCDMA/GSM"),
    NR_LTE_TDSCDMA_WCDMA(31, "5G/LTE/TD-SCDMA/WCDMA"),
    NR_LTE_TDSCDMA_GSM_WCDMA(32, "5G/LTE/TD-SCDMA/GSM/WCDMA"),
    NR_LTE_TDSCDMA_CDMA_EVDO_GSM_WCDMA(33, "5G/LTE/TD-SCDMA/CDMA/EvDo/GSM/WCDMA"),
    ;

    val id: String get() = name.lowercase()

    companion object {
        fun of(code: Int?): PreferredNetwork? = entries.firstOrNull { it.code == code }
        fun byId(id: String) = entries.firstOrNull { it.id == id }
    }
}

/** Signal bars (SignalStrength.getLevel, 0–4) as percent ⚠. */
object CellSignal {
    fun percent(level: Int): Int = (level.coerceIn(0, 4) * 25)
}

/**
 * Cellular radio state for the Telephony blocks of 0.33.0. Methods needing a privilege throw a
 * BlockFailure naming it.
 */
interface CellHost {
    /** Signal bars 0–4 of [subscriptionId] (null = default), null if unknown. */
    fun signalLevel(subscriptionId: Int?): Int?

    fun signalChanges(subscriptionId: Int?): Flow<Unit>

    /** Scans the nearby cells (fresh where Android allows), strongest first. */
    suspend fun cells(subscriptionId: Int?): List<CellTower>

    /** Emits when Android reports new cell information; may never emit (then blocks poll). */
    fun cellChanges(subscriptionId: Int?): Flow<Unit> = emptyFlow()

    fun serviceState(subscriptionId: Int?): MobileServiceState?

    /** RILConstants code of the preferred network, if readable without privileges; else null. */
    fun preferredNetwork(subscriptionId: Int?): Int? = null

    /** Silences a ringing call; false if Android refused (needs a privileged caller). */
    fun silenceRinger(): Boolean = false
}
