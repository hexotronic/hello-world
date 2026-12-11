package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.Choice
import app.flowpilot.engine.PermissionSpec
import app.flowpilot.expression.Value
import app.flowpilot.expression.toNumber
import app.flowpilot.expression.toText
import kotlinx.coroutines.flow.Flow
import java.util.Locale
import java.util.UUID

/**
 * A Bluetooth device as the blocks see it. [deviceClass] is Android's device class
 * (`BluetoothClass.getDeviceClass()`, e.g. 0x0418 for headphones); [rssi] and [advertisement]
 * come from scans only.
 */
data class BtDevice(
    val address: String,
    val name: String?,
    val deviceClass: Int = 0,
    val paired: Boolean = false,
    val connectable: Boolean = true,
    val rssi: Double? = null,
    val advertisement: Map<String, Value>? = null,
)

/** A connect or disconnect event; [device] may be null when Android doesn't say which device. */
data class BtConnectionEvent(val device: BtDevice?, val connected: Boolean)

/** Bluetooth profiles of Bluetooth device connect / disconnect / active set (⚠ list, RESEARCH §18.3). */
enum class BtProfile(val id: String, val label: String, val code: Int) {
    HEADSET("headset", "Headset", 1),
    A2DP("a2dp", "A2DP (media audio)", 2),
    HID_HOST("hid_host", "HID host (input device)", 4),
    PAN("pan", "PAN (tethering)", 5),
    HEARING_AID("hearing_aid", "Hearing aid", 21),
    LE_AUDIO("le_audio", "LE audio", 22),
}

/** Scan modes of Bluetooth device scan (⚠ names, RESEARCH §18.3). */
enum class BtScanMode(val id: String, val label: String, val lowEnergy: Boolean, val active: Boolean) {
    ACTIVE_DISCOVERY("active_discovery", "Active discovery", false, true),
    PASSIVE_DISCOVERY("passive_discovery", "Passive discovery", false, false),
    ACTIVE_LOW_ENERGY("active_low_energy", "Active low energy", true, true),
    PASSIVE_LOW_ENERGY("passive_low_energy", "Passive low energy", true, false),
}

/**
 * Device types of the Device type arguments (video V7: "Audiovisual: Headphones",
 * "Computer: Desktop" …), from Android's `BluetoothClass.Device`. A major class without a
 * minor one ([minor] false) matches every device of that class.
 */
object BtDeviceClass {
    data class Type(val id: String, val label: String, val value: Int, val minor: Boolean)

    private const val MAJOR_MASK = 0x1F00
    private const val DEVICE_MASK = 0x1FFC

    private fun major(id: String, label: String, value: Int) = Type(id, label, value, false)
    private fun minor(id: String, label: String, value: Int) = Type(id, label, value, true)

    val ALL: List<Type> = listOf(
        major("audiovisual", "Audiovisual", 0x0400),
        minor("audiovisual_camcorder", "Audiovisual: Camcorder", 0x0434),
        minor("audiovisual_car_audio", "Audiovisual: Car audio", 0x0420),
        minor("audiovisual_handsfree", "Audiovisual: Hands-free", 0x0408),
        minor("audiovisual_headphones", "Audiovisual: Headphones", 0x0418),
        minor("audiovisual_hifi_audio", "Audiovisual: HiFi audio", 0x0428),
        minor("audiovisual_loudspeaker", "Audiovisual: Loudspeaker", 0x0414),
        minor("audiovisual_microphone", "Audiovisual: Microphone", 0x0410),
        minor("audiovisual_portable_audio", "Audiovisual: Portable audio", 0x041C),
        minor("audiovisual_set_top_box", "Audiovisual: Set-top box", 0x0424),
        minor("audiovisual_vcr", "Audiovisual: VCR", 0x042C),
        minor("audiovisual_video_camera", "Audiovisual: Video camera", 0x0430),
        minor("audiovisual_video_conferencing", "Audiovisual: Video conferencing", 0x0440),
        minor("audiovisual_video_display_loudspeaker", "Audiovisual: Video display and loudspeaker", 0x043C),
        minor("audiovisual_video_gaming_toy", "Audiovisual: Video gaming toy", 0x0448),
        minor("audiovisual_video_monitor", "Audiovisual: Video monitor", 0x0438),
        minor("audiovisual_wearable_headset", "Audiovisual: Wearable headset", 0x0404),
        major("computer", "Computer", 0x0100),
        minor("computer_desktop", "Computer: Desktop", 0x0104),
        minor("computer_handheld", "Computer: Handheld PC/PDA", 0x0110),
        minor("computer_laptop", "Computer: Laptop", 0x010C),
        minor("computer_palm_size", "Computer: Palm-size PC/PDA", 0x0114),
        minor("computer_server", "Computer: Server", 0x0108),
        minor("computer_wearable", "Computer: Wearable", 0x0118),
        major("health", "Health", 0x0900),
        minor("health_blood_pressure", "Health: Blood pressure", 0x0904),
        minor("health_data_display", "Health: Data display", 0x091C),
        minor("health_glucose", "Health: Glucose", 0x0910),
        minor("health_pulse_oximeter", "Health: Pulse oximeter", 0x0914),
        minor("health_pulse_rate", "Health: Pulse rate", 0x0918),
        minor("health_thermometer", "Health: Thermometer", 0x0908),
        minor("health_weighing", "Health: Weighing", 0x090C),
        major("imaging", "Imaging", 0x0600),
        major("misc", "Miscellaneous", 0x0000),
        major("networking", "Networking", 0x0300),
        major("peripheral", "Peripheral", 0x0500),
        minor("peripheral_keyboard", "Peripheral: Keyboard", 0x0540),
        minor("peripheral_keyboard_pointing", "Peripheral: Keyboard and pointing", 0x05C0),
        minor("peripheral_pointing", "Peripheral: Pointing", 0x0580),
        major("phone", "Phone", 0x0200),
        minor("phone_cellular", "Phone: Cellular", 0x0204),
        minor("phone_cordless", "Phone: Cordless", 0x0208),
        minor("phone_isdn", "Phone: ISDN", 0x0214),
        minor("phone_modem", "Phone: Modem or gateway", 0x0210),
        minor("phone_smart", "Phone: Smartphone", 0x020C),
        major("toy", "Toy", 0x0800),
        minor("toy_controller", "Toy: Controller", 0x0810),
        minor("toy_doll", "Toy: Doll/action figure", 0x080C),
        minor("toy_game", "Toy: Game", 0x0814),
        minor("toy_robot", "Toy: Robot", 0x0804),
        minor("toy_vehicle", "Toy: Vehicle", 0x0808),
        major("uncategorized", "Uncategorized", 0x1F00),
        major("wearable", "Wearable", 0x0700),
        minor("wearable_glasses", "Wearable: Glasses", 0x0714),
        minor("wearable_helmet", "Wearable: Helmet", 0x0710),
        minor("wearable_jacket", "Wearable: Jacket", 0x070C),
        minor("wearable_pager", "Wearable: Pager", 0x0708),
        minor("wearable_wrist_watch", "Wearable: Wrist watch", 0x0704),
    )

    val CHOICES: List<Choice> = ALL.map { Choice(it.id, it.label) }

    fun byId(id: String): Type? = ALL.firstOrNull { it.id == id }

    /** True if [deviceClass] is of [type]; a null type matches everything. */
    fun matches(type: Type?, deviceClass: Int): Boolean = when {
        type == null -> true
        type.minor -> deviceClass and DEVICE_MASK == type.value
        else -> deviceClass and MAJOR_MASK == type.value
    }
}

/**
 * One entry of the Filters argument of Bluetooth device scan (an array of dictionaries, Automate
 * doc). Unknown keys are ignored; every given key must match.
 */
data class BtScanFilter(
    val address: String? = null,
    val name: String? = null,
    val advertisingType: Int? = null,
    val eddystoneUid: String? = null,
    val eddystoneUrl: String? = null,
    val iBeaconUuid: String? = null,
    val iBeaconMajor: Int? = null,
    val iBeaconMinor: Int? = null,
    val manufacturerId: Int? = null,
    val service: String? = null,
    val serviceData: String? = null,
    val serviceSolicitation: String? = null,
    val uri: String? = null,
) {
    fun matches(device: BtDevice): Boolean {
        val ad = device.advertisement.orEmpty()
        fun dict(key: String) = (ad[key] as? Value.Dict)?.entries
        fun texts(key: String) = (ad[key] as? Value.Arr)?.items?.map { it.toText().lowercase() }.orEmpty()
        val eddystone = dict("eddystone")
        val iBeacon = dict("iBeacon")
        return (address == null || address.equals(device.address, ignoreCase = true)) &&
            (name == null || name == device.name) &&
            (advertisingType == null || advertisingType.toString() in texts("types")) &&
            (eddystoneUid == null || eddystone?.get("uid")?.toText().equals(eddystoneUid, ignoreCase = true)) &&
            (eddystoneUrl == null || eddystone?.get("url")?.toText() == eddystoneUrl) &&
            (iBeaconUuid == null || iBeacon?.get("uuid")?.toText().equals(iBeaconUuid, ignoreCase = true)) &&
            (iBeaconMajor == null || iBeacon?.get("major")?.toNumber()?.toInt() == iBeaconMajor) &&
            (iBeaconMinor == null || iBeacon?.get("minor")?.toNumber()?.toInt() == iBeaconMinor) &&
            (manufacturerId == null || manufacturerId.toString() in texts("manufacturers")) &&
            (service == null || service.lowercase() in texts("services")) &&
            (serviceData == null || serviceData.lowercase() in texts("serviceData")) &&
            (serviceSolicitation == null || serviceSolicitation.lowercase() in texts("serviceSolicitations")) &&
            (uri == null || ad["uri"]?.toText() == uri)
    }

    companion object {
        /** Filters from the argument value; fails for values that are no array of dictionaries. */
        fun parse(value: Value): List<BtScanFilter> {
            if (value == Value.Null) return emptyList()
            val items = (value as? Value.Arr)?.items ?: listOf(value)
            return items.map { item ->
                val e = (item as? Value.Dict)?.entries
                    ?: throw BlockFailure("Filters: every entry must be a dictionary", "IllegalArgumentException")
                fun text(key: String) = e[key]?.takeIf { it != Value.Null }?.toText()
                fun sub(key: String) = (e[key] as? Value.Dict)?.entries
                fun int(v: Value?) = v?.takeIf { it != Value.Null }?.toNumber()?.toInt()
                BtScanFilter(
                    address = text("address"),
                    name = text("name"),
                    advertisingType = int(sub("advertising")?.get("type")),
                    eddystoneUid = sub("eddystone")?.get("uid")?.toText(),
                    eddystoneUrl = sub("eddystone")?.get("url")?.toText(),
                    iBeaconUuid = sub("iBeacon")?.get("uuid")?.toText(),
                    iBeaconMajor = int(sub("iBeacon")?.get("major")),
                    iBeaconMinor = int(sub("iBeacon")?.get("minor")),
                    manufacturerId = int(sub("manufacturerSpecific")?.get("companyId")),
                    service = text("service"),
                    serviceData = sub("serviceData")?.get("uuid")?.toText(),
                    serviceSolicitation = text("serviceSolicitation"),
                    uri = text("uri"),
                )
            }
        }
    }
}

/**
 * Parses Bluetooth LE advertising data (length-type-value records) into the dictionary that
 * Bluetooth device scan outputs (Automate doc: "eddystone", "iBeacon", "uri", "txPower"), plus
 * the lists the filters use ("services", "serviceData", "manufacturers", "types").
 */
object BtAdvertising {
    private const val TYPE_SERVICES_16_PARTIAL = 0x02
    private const val TYPE_SERVICES_16 = 0x03
    private const val TYPE_SERVICES_128_PARTIAL = 0x06
    private const val TYPE_SERVICES_128 = 0x07
    private const val TYPE_TX_POWER = 0x0A
    private const val TYPE_SOLICITATION_16 = 0x14
    private const val TYPE_SOLICITATION_128 = 0x15
    private const val TYPE_SERVICE_DATA_16 = 0x16
    private const val TYPE_URI = 0x24
    private const val TYPE_MANUFACTURER = 0xFF
    private const val EDDYSTONE = 0xFEAA
    private const val APPLE = 0x004C

    /** The 128-bit form of a 16-bit Bluetooth UUID. */
    fun uuid16(short: Int): String = String.format(Locale.ROOT, "0000%04x-0000-1000-8000-00805f9b34fb", short and 0xFFFF)

    fun parse(bytes: ByteArray): Map<String, Value> {
        val out = LinkedHashMap<String, Value>()
        val services = ArrayList<Value>()
        val serviceData = ArrayList<Value>()
        val solicitations = ArrayList<Value>()
        val manufacturers = ArrayList<Value>()
        val types = ArrayList<Value>()
        var i = 0
        while (i < bytes.size) {
            val length = bytes[i].toInt() and 0xFF
            if (length == 0 || i + 1 >= bytes.size) break
            val type = bytes[i + 1].toInt() and 0xFF
            val data = bytes.copyOfRange(i + 2, minOf(bytes.size, i + 1 + length))
            types += Value.of(type)
            when (type) {
                TYPE_SERVICES_16, TYPE_SERVICES_16_PARTIAL ->
                    for (k in 0 until data.size / 2) services += Value.Text(uuid16(u16(data, k * 2)))
                TYPE_SERVICES_128, TYPE_SERVICES_128_PARTIAL ->
                    for (k in 0 until data.size / 16) services += Value.Text(uuid128(data, k * 16))
                TYPE_SOLICITATION_16 -> for (k in 0 until data.size / 2) solicitations += Value.Text(uuid16(u16(data, k * 2)))
                TYPE_SOLICITATION_128 -> for (k in 0 until data.size / 16) solicitations += Value.Text(uuid128(data, k * 16))
                TYPE_TX_POWER -> if (data.isNotEmpty()) out["txPower"] = Value.of(data[0].toInt())
                TYPE_URI -> if (data.isNotEmpty()) out["uri"] = Value.Text(uriScheme(data[0].toInt() and 0xFF) + String(data, 1, data.size - 1, Charsets.UTF_8))
                TYPE_SERVICE_DATA_16 -> if (data.size >= 2) {
                    val uuid = u16(data, 0)
                    serviceData += Value.Text(uuid16(uuid))
                    if (uuid == EDDYSTONE) eddystone(data.copyOfRange(2, data.size), out)
                }
                TYPE_MANUFACTURER -> if (data.size >= 2) {
                    val company = u16(data, 0)
                    manufacturers += Value.of(company)
                    if (company == APPLE && data.size >= 25 && data[2].toInt() == 0x02 && data[3].toInt() == 0x15) {
                        out["iBeacon"] = Value.Dict(
                            linkedMapOf(
                                "uuid" to Value.Text(uuid128BigEndian(data, 4)),
                                "major" to Value.of(be16(data, 20)),
                                "minor" to Value.of(be16(data, 22)),
                            ),
                        )
                        if (!out.containsKey("txPower")) out["txPower"] = Value.of(data[24].toInt())
                    }
                }
            }
            i += length + 1
        }
        out["services"] = Value.Arr(services)
        out["serviceData"] = Value.Arr(serviceData)
        out["serviceSolicitations"] = Value.Arr(solicitations)
        out["manufacturers"] = Value.Arr(manufacturers)
        out["types"] = Value.Arr(types)
        return out
    }

    /** Eddystone frames: UID (0x00), URL (0x10), TLM (0x20). */
    private fun eddystone(frame: ByteArray, out: MutableMap<String, Value>) {
        if (frame.isEmpty()) return
        val e = (out["eddystone"] as? Value.Dict)?.entries ?: LinkedHashMap<String, Value>().also {
            out["eddystone"] = Value.Dict(it)
        }
        when (frame[0].toInt() and 0xFF) {
            0x00 -> if (frame.size >= 18) {
                e["uid"] = Value.Text(frame.copyOfRange(2, 18).joinToString("") { String.format(Locale.ROOT, "%02x", it) })
                if (!out.containsKey("txPower")) out["txPower"] = Value.of(frame[1].toInt())
            }
            0x10 -> if (frame.size >= 3) {
                val url = StringBuilder(urlScheme(frame[2].toInt() and 0xFF))
                for (b in frame.copyOfRange(3, frame.size)) {
                    val c = b.toInt() and 0xFF
                    url.append(if (c < URL_CODES.size) URL_CODES[c] else c.toChar().toString())
                }
                e["url"] = Value.Text(url.toString())
                if (!out.containsKey("txPower")) out["txPower"] = Value.of(frame[1].toInt())
            }
            0x20 -> if (frame.size >= 14 && frame[1].toInt() == 0) {
                e["batteryVoltage"] = Value.of(be16(frame, 2))
                val temp = be16(frame, 4)
                if (temp != 0x8000) e["hardwareTemperature"] = Value.of(temp.toShort() / 256.0)
                e["framesEmitted"] = Value.of(be32(frame, 6))
                e["uptime"] = Value.of(be32(frame, 10) / 10.0)
            }
        }
    }

    private val URL_CODES = listOf(
        ".com/", ".org/", ".edu/", ".net/", ".info/", ".biz/", ".gov/",
        ".com", ".org", ".edu", ".net", ".info", ".biz", ".gov",
    )

    private fun urlScheme(code: Int) = when (code) {
        0 -> "http://www."
        1 -> "https://www."
        2 -> "http://"
        3 -> "https://"
        else -> ""
    }

    /** URI scheme codes of the URI AD type; only the common ones, else the text stays as is. */
    private fun uriScheme(code: Int) = when (code) {
        0x16 -> "http:"
        0x17 -> "https:"
        else -> ""
    }

    private fun u16(d: ByteArray, at: Int) = (d[at].toInt() and 0xFF) or ((d[at + 1].toInt() and 0xFF) shl 8)
    private fun be16(d: ByteArray, at: Int) = ((d[at].toInt() and 0xFF) shl 8) or (d[at + 1].toInt() and 0xFF)
    private fun be32(d: ByteArray, at: Int): Long =
        ((d[at].toLong() and 0xFF) shl 24) or ((d[at + 1].toLong() and 0xFF) shl 16) or
            ((d[at + 2].toLong() and 0xFF) shl 8) or (d[at + 3].toLong() and 0xFF)

    /** 128-bit UUID in advertising (little-endian) byte order. */
    private fun uuid128(d: ByteArray, at: Int): String = uuid128BigEndian(d.copyOfRange(at, at + 16).reversedArray(), 0)

    private fun uuid128BigEndian(d: ByteArray, at: Int): String {
        var msb = 0L
        var lsb = 0L
        for (k in 0 until 8) msb = (msb shl 8) or (d[at + k].toLong() and 0xFF)
        for (k in 8 until 16) lsb = (lsb shl 8) or (d[at + k].toLong() and 0xFF)
        return UUID(msb, lsb).toString()
    }
}

/**
 * Value formats of Bluetooth GATT read, after the "characteristic presentation format" of the
 * Bluetooth Assigned Numbers ([code] is the format byte of that descriptor). ⚠ FlowPilot's own
 * list (RESEARCH §18.3).
 */
enum class GattFormat(val id: String, val label: String, val code: Int?, val bits: Int) {
    BOOLEAN("boolean", "boolean", 0x01, 1),
    UINT8("uint8", "uint8", 0x04, 8),
    UINT16("uint16", "uint16", 0x06, 16),
    UINT24("uint24", "uint24", 0x07, 24),
    UINT32("uint32", "uint32", 0x08, 32),
    UINT64("uint64", "uint64", 0x0A, 64),
    SINT8("sint8", "sint8", 0x0C, 8),
    SINT16("sint16", "sint16", 0x0E, 16),
    SINT24("sint24", "sint24", 0x0F, 24),
    SINT32("sint32", "sint32", 0x10, 32),
    SINT64("sint64", "sint64", 0x12, 64),
    FLOAT32("float32", "float32", 0x14, 32),
    FLOAT64("float64", "float64", 0x15, 64),
    SFLOAT("sfloat", "SFLOAT (IEEE-11073 16-bit)", 0x16, 16),
    FLOAT("float", "FLOAT (IEEE-11073 32-bit)", 0x17, 32),
    UTF8("utf8", "UTF-8 text", 0x19, 0),
    UTF16("utf16", "UTF-16 text", 0x1A, 0),
    BYTES("bytes", "Bytes (hexadecimal text)", null, 0),
    ;

    companion object {
        fun byCode(code: Int): GattFormat? = entries.firstOrNull { it.code == code }

        /**
         * Decodes [bytes] (little-endian, as GATT sends numbers) starting at bit [offset];
         * [exponent] is the decimal exponent of the presentation format (value × 10^exponent).
         */
        fun decode(bytes: ByteArray, format: GattFormat, offset: Int, exponent: Int = 0): Value {
            if (offset < 0) throw BlockFailure("Value offset must not be negative", "IllegalArgumentException")
            when (format) {
                UTF8 -> return Value.Text(String(bytes, offset / 8, maxOf(0, bytes.size - offset / 8), Charsets.UTF_8))
                UTF16 -> return Value.Text(String(bytes, offset / 8, maxOf(0, bytes.size - offset / 8), Charsets.UTF_16LE))
                BYTES -> return Value.Text(bytes.drop(offset / 8).joinToString("") { String.format(Locale.ROOT, "%02x", it) })
                else -> Unit
            }
            if (offset + format.bits > bytes.size * 8) {
                throw BlockFailure("Value too short for ${format.label} at bit $offset", "IndexOutOfBoundsException")
            }
            var raw = 0L
            for (bit in 0 until format.bits) {
                val at = offset + bit
                if ((bytes[at / 8].toInt() shr (at % 8)) and 1 == 1) raw = raw or (1L shl bit)
            }
            fun signed(): Long = if (format.bits < 64 && raw and (1L shl (format.bits - 1)) != 0L) raw - (1L shl format.bits) else raw
            val number: Double = when (format) {
                BOOLEAN -> return Value.of(raw and 1L == 1L)
                UINT8, UINT16, UINT24, UINT32 -> raw.toDouble()
                UINT64 -> java.lang.Long.toUnsignedString(raw).toDouble()
                SINT8, SINT16, SINT24, SINT32, SINT64 -> signed().toDouble()
                FLOAT32 -> java.lang.Float.intBitsToFloat(raw.toInt()).toDouble()
                FLOAT64 -> java.lang.Double.longBitsToDouble(raw)
                SFLOAT -> ieee11073(raw.toInt(), 12, 4)
                FLOAT -> ieee11073(raw.toInt(), 24, 8)
            }
            return Value.of(if (exponent == 0) number else number * Math.pow(10.0, exponent.toDouble()))
        }

        /** IEEE-11073 short/long float: signed mantissa × 10^signed exponent, with special values. */
        private fun ieee11073(raw: Int, mantissaBits: Int, exponentBits: Int): Double {
            val mantissaMask = (1 shl mantissaBits) - 1
            var mantissa = raw and mantissaMask
            var exponent = (raw ushr mantissaBits) and ((1 shl exponentBits) - 1)
            val nan = if (mantissaBits == 12) 0x07FF else 0x007FFFFF
            // Special values (exponent 0): NaN, NRes and reserved are NaN, then ±infinity.
            if (exponent == 0) when (mantissa) {
                nan, nan + 1, nan + 2 -> return Double.NaN
                nan - 1 -> return Double.POSITIVE_INFINITY
                nan + 3 -> return Double.NEGATIVE_INFINITY
            }
            if (mantissa >= 1 shl (mantissaBits - 1)) mantissa -= 1 shl mantissaBits
            if (exponent >= 1 shl (exponentBits - 1)) exponent -= 1 shl exponentBits
            return mantissa * Math.pow(10.0, exponent.toDouble())
        }
    }
}

/** A characteristic value read over GATT, with the presentation format if the device has one. */
data class GattValue(val bytes: ByteArray, val formatCode: Int? = null, val exponent: Int = 0) {
    override fun equals(other: Any?) =
        other is GattValue && bytes.contentEquals(other.bytes) && formatCode == other.formatCode && exponent == other.exponent

    override fun hashCode() = bytes.contentHashCode() * 31 + (formatCode ?: 0) + exponent
}

/** Where a GATT characteristic is: service and characteristic UUIDs, optional instance ids. */
data class GattTarget(val service: UUID, val serviceInstance: Int?, val characteristic: UUID, val characteristicInstance: Int?)

/**
 * Bluetooth for the Bluetooth blocks. Methods fail with a BlockFailure if the device has no
 * Bluetooth or a privilege is missing; operations Android reserves for system apps
 * ("not officially supported") return false or throw, as documented per method.
 */
interface BluetoothHost {
    /** True if the device has Bluetooth at all. */
    fun available(): Boolean

    fun isEnabled(): Boolean

    /** Emits whenever Bluetooth is switched on (true) or off (false). */
    fun enabledChanges(): Flow<Boolean>

    /** Switches Bluetooth; may ask the user (Android 13+). Fails if Android refuses. */
    suspend fun setEnabled(enabled: Boolean)

    /** Paired (bonded) devices. */
    fun paired(): List<BtDevice>

    /** A device by address, also an unpaired one; null if the address is invalid. */
    fun device(address: String): BtDevice?

    /** Devices connected right now, as far as Android tells (Automate: "may be unreliable"). */
    suspend fun connected(): List<BtDevice>

    /** Connect and disconnect events of any device. */
    fun connectionEvents(): Flow<BtConnectionEvent>

    /**
     * Asks Android to connect [device] for [profile]; with [wait] suspends until it is connected
     * (true) or the attempt failed (false). False also when Android refuses (not officially supported).
     */
    suspend fun connect(device: BtDevice, profile: BtProfile, wait: Boolean): Boolean

    /** Disconnects [profile] of [device]; false if Android refused. */
    suspend fun disconnect(device: BtDevice, profile: BtProfile): Boolean

    /** Pairs with [device], suspending until pairing finished; false if it failed or was cancelled. */
    suspend fun pair(device: BtDevice): Boolean

    /** Removes the pairing; false if Android refused. */
    suspend fun unpair(device: BtDevice): Boolean

    /** One scan; the result lists every device found (unfiltered, unsorted). */
    suspend fun scan(mode: BtScanMode, filters: List<BtScanFilter>, connectableOnly: Boolean): List<BtDevice>

    /** Live discovery for the pick dialog: paired devices first, then each device found. */
    fun discover(): Flow<BtDevice>

    /**
     * Reads a characteristic; with [notify] waits for the next notification/indication instead.
     * Null if the device, service or characteristic was not found.
     */
    suspend fun gattRead(device: BtDevice, target: GattTarget, notify: Boolean): GattValue?

    /** True if Bluetooth tethering is on; fails if Android refuses to tell. */
    suspend fun tetheringOn(): Boolean

    /** Fails if Android refuses (needs privileged access on most devices). */
    suspend fun setTethering(enabled: Boolean)

    /** Sets (or with null clears) the active device of [profile]; false if refused or failed. */
    suspend fun setActive(device: BtDevice?, profile: BtProfile): Boolean

    /**
     * Starts Bluetooth SCO audio and suspends until it is connected. With [keepEnabled] SCO is
     * started again whenever it stops (after a call …) until [stopSco].
     */
    suspend fun startSco(keepEnabled: Boolean)

    /** Stops SCO audio started by [startSco]; called from fiber stop, so it must not block. */
    fun stopSco()
}

/** Permissions of the Bluetooth blocks; the app maps them to privileges. */
object BluetoothPermissions {
    const val CONNECT = "android.permission.BLUETOOTH_CONNECT"
    const val SCAN = "android.permission.BLUETOOTH_SCAN"

    /** Video V6: Automate names it "connect to paired Bluetooth devices". */
    internal val connect = PermissionSpec(CONNECT, "connect to paired Bluetooth devices")
    internal val scan = PermissionSpec(SCAN, "scan for nearby Bluetooth devices")
}

/** Picks the device of the Device address / Device name arguments, as Automate does. */
object BtDevices {
    /**
     * With [address]: that device (paired or not). With only [name]: the paired device of that
     * name. Neither: the first paired device. Null if none matches.
     */
    fun resolve(host: BluetoothHost, address: String?, name: String?): BtDevice? {
        val paired = host.paired()
        if (!address.isNullOrBlank()) {
            return paired.firstOrNull { it.address.equals(address, ignoreCase = true) } ?: host.device(address.trim())
        }
        if (!name.isNullOrBlank()) return paired.firstOrNull { it.name == name }
        return paired.firstOrNull()
    }
}
