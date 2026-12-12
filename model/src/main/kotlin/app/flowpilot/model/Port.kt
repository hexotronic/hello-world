package app.flowpilot.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Connection points of a block. The serial names are the keys used in the `exits` map of the
 * flow JSON (see docs/schema/flow.schema.json).
 */
@Serializable
enum class Port(val id: String) {
    /** Action blocks: proceed after the action completed. */
    @SerialName("ok") OK("ok"),

    /** Decision blocks: condition true. */
    @SerialName("yes") YES("yes"),

    /** Decision blocks: condition false. */
    @SerialName("no") NO("no"),

    /** Failure catch: path taken when a later block of the same fiber fails. */
    @SerialName("fail") FAIL("fail"),

    /** Fork: path of the newly created child fiber. */
    @SerialName("new") NEW("new"),

    /** For each: path taken once per iteration. */
    @SerialName("do") DO("do"),

    /** Flow beginning: path of the started fiber. */
    @SerialName("go") GO("go"),

    /** Go to: path taken when no Label has the requested value ("N/A"). */
    @SerialName("na") NA("na"),

    /** Key pressed: path taken when the key was released. */
    @SerialName("up") UP("up"),

    /** Process text selection: the selected text can be replaced (Process text set). */
    @SerialName("set") SET("set");

    companion object {
        fun fromId(id: String): Port? = entries.firstOrNull { it.id == id }
    }
}
