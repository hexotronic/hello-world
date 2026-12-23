package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.CurrentValue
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import java.util.Locale

private val CHANGED = ProceedMode("when_changed", "When changed", "Pause until the setting has changed.")

private fun BlockContext.argText(id: String) = text(id)?.trim()?.ifEmpty { null }

private fun <T> live(changes: Flow<*>, label: String, read: () -> T?): Flow<List<CurrentValue>> =
    CurrentValue.onChange(changes) { listOf(CurrentValue(label, runCatching { read() }.getOrNull()?.toString())) }
        .catch { emit(listOf(CurrentValue(label, null))) }

private const val PRIVILEGED_NOTICE = "Needs the privileged service. This feature isn't officially supported " +
    "by Android and may not work on all devices."

private suspend fun BlockContext.privilegedCommand(shells: ShellHosts, command: List<String>): ShellResult {
    val state = shells.privileged.state()
    if (state != PrivilegedState.READY) throw PrivilegedPermissions.unavailable(state)
    val result = waitFor { shells.privileged.exec(command) }
    if (result.exitCode != 0) {
        throw BlockFailure("${command.joinToString(" ")} failed: ${(result.error.ifBlank { result.output }).trim()}", "IllegalStateException")
    }
    return result
}

private suspend fun BlockContext.privilegedCall(shells: ShellHosts, op: PrivilegedSysOp, arg: String, flag: Int = 0) {
    val state = shells.privileged.state()
    if (state != PrivilegedState.READY) throw PrivilegedPermissions.unavailable(state)
    waitFor { shells.privileged.system(op, arg, flag) }
}

// ---------------------------------------------------------------- Do Not Disturb

private val INTERRUPTION_CHOICES = InterruptionFilter.entries.map { Choice(it.id, it.label) }

/** Interruptions?: checks or awaits the Do Not Disturb state. */
class InterruptionsBlock(private val hosts: SystemSettingsHosts) : BlockDefinition {
    override val typeId = "settings.interruptions"
    override val displayName = "Interruptions?"
    override val description = "Checks the interruptions (Do Not Disturb) setting: YES if it is one of the chosen ones, " +
        "else NO. When changed: pauses until it changed to, or away from, the chosen ones. Without a choice the fiber " +
        "only gets the current setting (YES), or waits for any change."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, CHANGED)
    override val params = listOf(
        ParamSpec("interruptions", "Interruptions", ParamType.CHOICES, choices = INTERRUPTION_CHOICES,
            help = "Settings to check for; none checked = no check."),
    )
    override val outputs = listOf(OutputSpec("current", "Current interruptions",
        "1 = always, 2 = priority only, 3 = total silence, 4 = alarms only."))

    override fun liveValues(block: Block) = live(hosts.settings.interruptionChanges(), "Interruptions") {
        InterruptionFilter.ofValue(hosts.settings.interruptionFilter())?.label
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val wanted = ctx.choiceIds("interruptions").mapTo(HashSet()) { id ->
            (InterruptionFilter.of(id) ?: invalidArgument("Interruptions", "unknown setting '$id'")).value
        }
        val settings = hosts.settings
        fun matches() = wanted.isEmpty() || settings.interruptionFilter() in wanted
        if (ctx.proceed == CHANGED.id) {
            val before = settings.interruptionFilter()
            val initial = matches()
            ctx.waitFor {
                settings.interruptionChanges().first {
                    if (wanted.isEmpty()) settings.interruptionFilter() != before else matches() != initial
                }
            }
        }
        ctx.setOutput("current", Value.of(settings.interruptionFilter()))
        return if (matches()) Port.YES else Port.NO
    }
}

/** Interruptions set: requests a Do Not Disturb state. */
class InterruptionsSetBlock(private val hosts: SystemSettingsHosts) : BlockDefinition {
    override val typeId = "settings.interruptions_set"
    override val displayName = "Interruptions set"
    override val description = "Requests a change of the interruptions (Do Not Disturb) setting. The fiber proceeds " +
        "immediately. Android may not apply it, depending on other requests and rules."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.ACTION
    override val permissions = listOf(ContentPermissions.notificationPolicy)
    override val params = listOf(
        ParamSpec("interruptions", "Interruptions", ParamType.CHOICE, Value.Text(InterruptionFilter.ALL.id),
            choices = INTERRUPTION_CHOICES, help = "Setting to request; default is Always."),
    )

    override fun summary(block: Block) = block.paramText("interruptions")
        ?.let { id -> InterruptionFilter.of(id)?.let { "Interruptions ${it.label.lowercase()}" } } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val id = ctx.text("interruptions") ?: InterruptionFilter.ALL.id
        val filter = InterruptionFilter.of(id) ?: invalidArgument("Interruptions", "unknown setting '$id'")
        hosts.settings.setInterruptionFilter(filter.value)
        return Port.OK
    }
}

private val EFFECT_CHOICES = SuppressedEffects.ALL.map { (id, label) -> Choice(id, label) }

/** Notification policy get: reads which notifications bypass Do Not Disturb. */
class NotificationPolicyGetBlock(private val hosts: SystemSettingsHosts) : BlockDefinition {
    override val typeId = "settings.notification_policy_get"
    override val displayName = "Notification policy get"
    override val description = "Gets which \"priority\" notifications bypass Do Not Disturb. When changed: pauses until " +
        "the policy was modified. Plain categories give \"allow\" or \"deny\"; calls and messages \"any\", " +
        "\"contacts\", \"starred\" or \"none\"; conversations \"any\", \"important\" or \"none\"."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, CHANGED)
    override val outputs = PolicyField.entries.map {
        OutputSpec(it.id, "Current ${it.label.lowercase()} policy", if (it.minSdk > 23) "Android ${sdkName(it.minSdk)}+." else "")
    } + OutputSpec("blocked", "Currently blocked disturbances",
        "Bits of the suppressed effects: 4 full screen, 8 light, 16 pop on screen, 32 status bar, 64 badge, " +
            "128 ambient display, 256 notification list.")

    override fun liveValues(block: Block) = live(hosts.settings.policyChanges(), "Calls") {
        PolicyField.CALLS.read(hosts.settings.notificationPolicy())
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val settings = hosts.settings
        if (ctx.proceed == CHANGED.id) {
            val before = settings.notificationPolicy()
            ctx.waitFor { settings.policyChanges().first { settings.notificationPolicy() != before } }
        }
        val policy = settings.notificationPolicy()
        for (field in PolicyField.entries) ctx.setOutput(field.id, Value.Text(field.read(policy)))
        ctx.setOutput("blocked", Value.of(policy.suppressedEffects))
        return Port.OK
    }
}

/** Notification policy set: changes which notifications bypass Do Not Disturb. */
class NotificationPolicySetBlock(private val hosts: SystemSettingsHosts) : BlockDefinition {
    override val typeId = "settings.notification_policy_set"
    override val displayName = "Notification policy set"
    override val description = "Sets which \"priority\" notifications bypass Do Not Disturb. Unset fields stay " +
        "unchanged. The fiber proceeds immediately."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.ACTION
    override val permissions = listOf(ContentPermissions.notificationPolicy)
    override val params = PolicyField.entries.map { field ->
        ParamSpec(field.id, field.label, ParamType.CHOICE, choices = field.kind.choices.map { (id, label) -> Choice(id, label) },
            help = "Policy for ${field.label.lowercase()}; default is to leave it unchanged." +
                if (field.minSdk > 23) " Android ${sdkName(field.minSdk)}+." else "")
    } + ParamSpec("blocked", "Block disturbances", ParamType.CHOICES, choices = EFFECT_CHOICES,
        help = "Effects to suppress while Do Not Disturb is on; default is to leave them unchanged.")

    override suspend fun execute(ctx: BlockContext): Port {
        val settings = hosts.settings
        var policy = settings.notificationPolicy()
        for (field in PolicyField.entries) {
            val id = ctx.argText(field.id) ?: continue
            policy = field.write(policy, id) ?: invalidArgument(field.label, "unknown policy '$id'")
        }
        if (ctx.isParamSet("blocked") && ctx.param("blocked") != Value.Null) {
            policy = policy.copy(suppressedEffects = ctx.choiceIds("blocked").fold(0) { acc, id ->
                acc or (SuppressedEffects.ALL.firstOrNull { it.first == id }?.third ?: invalidArgument("Block disturbances", "unknown effect '$id'"))
            })
        }
        settings.setNotificationPolicy(policy)
        return Port.OK
    }
}

// ---------------------------------------------------------------- Ringtones

private val RINGTONE_TYPE = ParamSpec("type", "Ringtone type", ParamType.CHOICE, Value.Text(RingtoneType.RINGTONE.id),
    choices = RingtoneType.entries.map { Choice(it.id, it.label) }, help = "Which default sound; default is Ringtone.")

private fun BlockContext.ringtoneType(): RingtoneType {
    val id = text("type") ?: RingtoneType.RINGTONE.id
    return RingtoneType.entries.firstOrNull { it.id == id } ?: invalidArgument("Ringtone type", "unknown type '$id'")
}

/** Ringtone get: gets the URI of a default sound. */
class RingtoneGetBlock(private val hosts: SystemSettingsHosts) : BlockDefinition {
    override val typeId = "settings.ringtone_get"
    override val displayName = "Ringtone get"
    override val description = "Gets the sound used as default ringtone, notification or alarm sound. The fiber proceeds " +
        "immediately. Null means silent."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.ACTION
    override val params = listOf(RINGTONE_TYPE)
    override val outputs = listOf(OutputSpec("uri", "Sound URI"))

    override suspend fun execute(ctx: BlockContext): Port {
        ctx.setOutput("uri", Value.of(hosts.settings.ringtone(ctx.ringtoneType().value)))
        return Port.OK
    }
}

/** Ringtone set: sets a default sound. */
class RingtoneSetBlock(private val hosts: SystemSettingsHosts) : BlockDefinition {
    override val typeId = "settings.ringtone_set"
    override val displayName = "Ringtone set"
    override val description = "Sets the sound used as default ringtone, notification or alarm sound. The fiber proceeds " +
        "immediately. Since Android 13 only media content URIs work reliably, e.g. from Ringtone pick?."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.ACTION
    override val permissions = listOf(ContentPermissions.writeSettings)
    override val params = listOf(RINGTONE_TYPE, ParamSpec("uri", "Sound URI", ParamType.TEXT, help = "URI of the sound; empty = silent.", picker = ParamPicker.SOUND))

    override suspend fun execute(ctx: BlockContext): Port {
        hosts.settings.setRingtone(ctx.ringtoneType().value, ctx.argText("uri"))
        return Port.OK
    }
}

// ---------------------------------------------------------------- Input methods

/** Input method pick?: lets the user choose a soft keyboard (and subtype). */
class InputMethodPickBlock(ui: UiHosts, private val hosts: SystemSettingsHosts) : DialogBlock(ui) {
    override val typeId = "settings.input_method_pick"
    override val displayName = "Input method pick?"
    override val description = "Lets the user choose an input method (soft keyboard). YES when chosen, NO when the dialog " +
        "was cancelled or the timeout expired. It doesn't change the keyboard: use Input method set for that."
    override val category = BlockCategory.SETTINGS
    override val params = listOf(
        ParamSpec("enabled", "Enabled", ParamType.BOOLEAN, Value.TRUE, help = "Only show enabled input methods."),
        ParamSpec("subtypes", "Subtypes", ParamType.BOOLEAN, Value.TRUE,
            help = "Show the subtypes, usually the languages, if the input method has them."),
    ) + DIALOG_TAIL
    override val outputs = listOf(
        OutputSpec("inputMethod", "Input method", "Id of the input method, e.g. \"com.example.keyboard/.Ime\"."),
        OutputSpec("subtype", "Input method subtype", "Number of the subtype as Android stores it; null if none."),
    )

    override fun summary(block: Block) = displayName

    override fun request(ctx: BlockContext): DialogRequest {
        val entries = hosts.settings.inputMethods(ctx.param("enabled").truthy, ctx.param("subtypes").truthy)
        if (entries.isEmpty()) throw BlockFailure("No input methods found", "IllegalStateException")
        return DialogRequest.Choice(
            null,
            entries.map { e ->
                ChoiceItem(
                    Value.Arr(arrayListOf(Value.Text(e.id), e.subtype?.let { Value.of(it) } ?: Value.Null)),
                    e.subtypeLabel?.let { "${e.label} – $it" } ?: e.label,
                    e.id,
                )
            },
            emptyList(), multiSelect = false, allowNone = false, sort = false,
        )
    }

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val key = (result as? DialogResult.Chosen)?.keys?.firstOrNull() as? Value.Arr ?: return Port.NO
        ctx.setOutput("inputMethod", key.items.getOrElse(0) { Value.Null })
        ctx.setOutput("subtype", key.items.getOrElse(1) { Value.Null })
        return Port.YES
    }
}

/** Input method set: switches the default soft keyboard through the privileged service. */
class InputMethodSetBlock(private val hosts: SystemSettingsHosts) : BlockDefinition {
    override val typeId = "settings.input_method_set"
    override val displayName = "Input method set"
    override val description = "Sets the default input method (soft keyboard). The fiber proceeds immediately. Use Input " +
        "method pick? to let the user choose one. Runs \"ime enable\", \"ime set\" and stores the subtype."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.ACTION
    override val notice = PRIVILEGED_NOTICE
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val params = listOf(
        ParamSpec("inputMethod", "Input method", ParamType.TEXT, help = "Id of the input method, as Input method pick? gives it.", picker = ParamPicker.INPUT_METHOD),
        ParamSpec("subtype", "Input method subtype", ParamType.NUMBER, help = "Subtype, as Input method pick? gives it; default is none."),
        ParamSpec("enable", "Enable", ParamType.BOOLEAN, Value.FALSE, help = "Enable the input method first if it is disabled."),
    )

    override fun summary(block: Block) = block.paramText("inputMethod")?.let { "Keyboard ${it.substringBefore('/')}" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val id = ctx.argText("inputMethod") ?: invalidArgument("Input method", "is required")
        if (!INPUT_METHOD_ID.matches(id)) invalidArgument("Input method", "'$id' is no input method id")
        val subtype = ctx.number("subtype", "Input method subtype")?.toLong()
        if (ctx.param("enable").truthy) ctx.privilegedCommand(hosts.shells, listOf("ime", "enable", id))
        ctx.privilegedCommand(hosts.shells, listOf("ime", "set", id))
        if (subtype != null) {
            ctx.privilegedCommand(hosts.shells, listOf("settings", "put", "secure", "selected_input_method_subtype", subtype.toInt().toString()))
        }
        return Port.OK
    }

    private companion object {
        val INPUT_METHOD_ID = Regex("^[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+$")
    }
}

// ---------------------------------------------------------------- Language, properties

/** System language get: gets (or awaits a change of) the system language. */
class SystemLanguageGetBlock(private val hosts: SystemSettingsHosts) : BlockDefinition {
    override val typeId = "settings.system_language_get"
    override val displayName = "System language get"
    override val description = "Gets the system language as language tag, e.g. \"en-US\". When changed: pauses until " +
        "the system language has changed."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, CHANGED)
    override val outputs = listOf(OutputSpec("language", "Language"))

    override fun liveValues(block: Block) = live(hosts.settings.languageChanges(), "Language") { hosts.settings.language() }

    override suspend fun execute(ctx: BlockContext): Port {
        val settings = hosts.settings
        if (ctx.proceed == CHANGED.id) {
            val before = settings.language()
            ctx.waitFor { settings.languageChanges().first { settings.language() != before } }
        }
        ctx.setOutput("language", Value.Text(settings.language()))
        return Port.OK
    }
}

/** System language set: changes the system language through the privileged service. */
class SystemLanguageSetBlock(private val hosts: SystemSettingsHosts) : BlockDefinition {
    override val typeId = "settings.system_language_set"
    override val displayName = "System language set"
    override val description = "Sets the system language, e.g. \"de-DE\"; several as comma separated list in order of " +
        "preference. The fiber proceeds immediately. Caution: changing the language is slow, apps restart and may crash."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.ACTION
    override val notice = PRIVILEGED_NOTICE
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val params = listOf(
        ParamSpec("language", "Language", ParamType.TEXT, suggestions = listOf("en-US", "en-GB", "de-DE", "fr-FR", "es-ES", "it-IT"),
            help = "Language tag to change to; not every language is available. Default is no change."),
    )

    override fun summary(block: Block) = block.paramText("language")?.let { "Language $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val tags = ctx.argText("language")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (tags.isEmpty()) return Port.OK
        for (tag in tags) {
            if (Locale.forLanguageTag(tag).language.isEmpty()) invalidArgument("Language", "'$tag' is no language tag")
        }
        ctx.privilegedCall(hosts.shells, PrivilegedSysOp.SET_LOCALES, tags.joinToString(","))
        return Port.OK
    }
}

/** System property get: reads a system property ("getprop"). */
class SystemPropertyGetBlock(private val hosts: SystemSettingsHosts) : BlockDefinition {
    override val typeId = "settings.system_property_get"
    override val displayName = "System property get"
    override val description = "Gets the value of a system property, always as text. The fiber proceeds immediately. " +
        "Property names vary between devices; some can't be read by apps."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("name", "Name", ParamType.TEXT, suggestions = PROPERTY_NAMES, help = "Name of the property, e.g. ro.product.model."),
    )
    override val outputs = listOf(OutputSpec("value", "Current value", "Text value; null if unset."))

    override fun summary(block: Block) = block.paramText("name")?.let { "Get $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val name = ctx.argText("name") ?: invalidArgument("Name", "is required")
        if (!PROPERTY_NAME.matches(name)) invalidArgument("Name", "'$name' is no property name")
        ctx.setOutput("value", Value.of(ctx.waitFor { hosts.settings.systemProperty(name) }))
        return Port.OK
    }

    private companion object {
        val PROPERTY_NAME = Regex("^[A-Za-z0-9_.\\-:@]+$")
        val PROPERTY_NAMES = listOf(
            "ro.product.brand", "ro.product.build.fingerprint", "ro.product.device", "ro.product.manufacturer",
            "ro.product.model", "ro.product.name", "ro.product.vendor.brand", "ro.product.vendor.device",
            "ro.product.vendor.manufacturer", "ro.product.vendor.model", "ro.product.vendor.name",
            "ro.vendor.build.fingerprint", "ro.build.version.release", "ro.build.version.security_patch",
        )
    }
}

// ---------------------------------------------------------------- Wallpaper

private val WHICH = ParamSpec("which", "Which", ParamType.CHOICE, Value.Text("system"),
    choices = listOf(Choice("system", "System"), Choice("lock", "Lock screen")),
    help = "System (home screen) or lock screen wallpaper; default is System.")

private fun BlockContext.lockScreen(): Boolean = when (val id = text("which") ?: "system") {
    "system" -> false
    "lock" -> true
    else -> invalidArgument("Which", "unknown wallpaper '$id'")
}

/** Wallpaper colors get: gets the main colors of a wallpaper. */
class WallpaperColorsGetBlock(private val hosts: SystemSettingsHosts) : BlockDefinition {
    override val typeId = "settings.wallpaper_colors_get"
    override val displayName = "Wallpaper colors get"
    override val description = "Gets the main colors of the wallpaper as color model and normalized components (0–1). " +
        "When changed: pauses until the wallpaper colors have changed. Android 8.1+."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, CHANGED)
    override val params = listOf(WHICH.copy(help = "Colors of the System or the Lock screen wallpaper; default is System."))
    override val outputs = listOf(
        OutputSpec("model", "Color model", "Name of the color model, e.g. \"RGB\"; null if unavailable."),
        OutputSpec("primary", "Primary color components", "Array of the components; null if unavailable."),
        OutputSpec("secondary", "Secondary color components"),
        OutputSpec("tertiary", "Tertiary color components"),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val lock = ctx.lockScreen()
        val settings = hosts.settings
        if (ctx.proceed == CHANGED.id) {
            val before = settings.wallpaperColors(lock)
            ctx.waitFor { settings.wallpaperColorChanges().first { settings.wallpaperColors(lock) != before } }
        }
        val colors = settings.wallpaperColors(lock)
        fun arr(c: List<Double>?) = c?.let { Value.Arr(it.mapTo(ArrayList()) { v -> Value.of(v) }) } ?: Value.Null
        ctx.setOutput("model", Value.of(colors?.model))
        ctx.setOutput("primary", arr(colors?.primary))
        ctx.setOutput("secondary", arr(colors?.secondary))
        ctx.setOutput("tertiary", arr(colors?.tertiary))
        return Port.OK
    }
}

/** Wallpaper image set: sets an image as wallpaper, or clears it. */
class WallpaperImageSetBlock(private val hosts: SystemSettingsHosts, private val content: ContentHosts) : BlockDefinition {
    override val typeId = "settings.wallpaper_image_set"
    override val displayName = "Wallpaper image set"
    override val description = "Sets a PNG or JPEG image as wallpaper. The fiber pauses until the image is loaded and " +
        "set. An empty image URI clears the wallpaper back to the system default."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("image", "Image URI", ParamType.TEXT, help = "Content URI or file path of the image; default clears the wallpaper.", picker = ParamPicker.FILE),
        WHICH,
    )

    override fun summary(block: Block) = block.paramText("image")?.let { "Wallpaper $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val image = ctx.argText("image")
        val lock = ctx.lockScreen()
        if (image == null) {
            ctx.waitFor { hosts.settings.setWallpaperImage(null, null, lock) }
        } else if (URI_SCHEME.containsMatchIn(image)) {
            ctx.waitFor { hosts.settings.setWallpaperImage(image, null, lock) }
        } else {
            content.storage.checkAccess()
            val file = content.storage.resolve(image)
            ctx.waitFor { hosts.settings.setWallpaperImage(null, file, lock) }
        }
        return Port.OK
    }

    private companion object {
        val URI_SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    }
}

/** Wallpaper live set: sets a live wallpaper through the privileged service. */
class WallpaperLiveSetBlock(private val hosts: SystemSettingsHosts) : BlockDefinition {
    override val typeId = "settings.wallpaper_live_set"
    override val displayName = "Wallpaper live set"
    override val description = "Sets a live wallpaper service as wallpaper. The fiber pauses until it is set. The lock " +
        "screen needs Android 14+."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.ACTION
    override val notice = PRIVILEGED_NOTICE
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val params = listOf(
        ParamSpec("package", "Package", ParamType.TEXT, picker = ParamPicker.PACKAGE, help = "Package of the wallpaper service."),
        ParamSpec("serviceClass", "Service class", ParamType.TEXT, help = "Class name of the wallpaper service; may start with '.'."),
        WHICH,
    )

    override fun summary(block: Block) = block.paramText("package")?.let { "Live wallpaper $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val pkg = ctx.argText("package") ?: invalidArgument("Package", "is required")
        val cls = ctx.argText("serviceClass") ?: invalidArgument("Service class", "is required")
        val component = "$pkg/${if (cls.startsWith('.')) pkg + cls else cls}"
        ctx.privilegedCall(hosts.shells, PrivilegedSysOp.SET_LIVE_WALLPAPER, component, if (ctx.lockScreen()) 2 else 1)
        return Port.OK
    }
}

// ---------------------------------------------------------------- CyanogenMod / LineageOS profiles

/** CyanogenMod profile?: checks or awaits the active system profile. */
class CmProfileBlock(private val hosts: SystemSettingsHosts) : BlockDefinition {
    override val typeId = "settings.cm_profile"
    override val displayName = "CyanogenMod profile?"
    override val description = "Checks the active CyanogenMod (LineageOS) system profile: YES if it has the given UUID, " +
        "else NO. When changed: pauses until it changed to, or away from, that profile. Without a UUID the fiber only " +
        "gets the active profile (YES), or waits for any change."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, CHANGED)
    override val notice = "Needs CyanogenMod or a LineageOS version with system profiles; doesn't work on other systems."
    override val params = listOf(ParamSpec("uuid", "Profile UUID", ParamType.TEXT, help = "UUID of the profile to check for."))
    override val outputs = listOf(OutputSpec("uuid", "Active profile UUID"), OutputSpec("name", "Active profile name"))

    override suspend fun execute(ctx: BlockContext): Port {
        val wanted = ctx.argText("uuid")?.lowercase()
        val settings = hosts.settings
        fun active() = settings.activeProfile()
        fun matches() = wanted == null || active()?.uuid?.lowercase() == wanted
        if (ctx.proceed == CHANGED.id) {
            val before = active()
            val initial = matches()
            ctx.waitFor {
                settings.profileChanges().first { if (wanted == null) active() != before else matches() != initial }
            }
        }
        val profile = active()
        ctx.setOutput("uuid", Value.of(profile?.uuid))
        ctx.setOutput("name", Value.of(profile?.name))
        return if (matches()) Port.YES else Port.NO
    }
}

/** CyanogenMod profile set: activates a system profile. */
class CmProfileSetBlock(private val hosts: SystemSettingsHosts) : BlockDefinition {
    override val typeId = "settings.cm_profile_set"
    override val displayName = "CyanogenMod profile set"
    override val description = "Activates a CyanogenMod (LineageOS) system profile. The fiber proceeds immediately."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.ACTION
    override val notice = "Needs CyanogenMod or a LineageOS version with system profiles; doesn't work on other systems."
    override val params = listOf(ParamSpec("uuid", "Profile UUID", ParamType.TEXT, help = "UUID of the profile to activate."))

    override suspend fun execute(ctx: BlockContext): Port {
        val uuid = ctx.argText("uuid") ?: invalidArgument("Profile UUID", "is required")
        runCatching { java.util.UUID.fromString(uuid) }.getOrElse { invalidArgument("Profile UUID", "'$uuid' is no UUID") }
        hosts.settings.setActiveProfile(uuid)
        return Port.OK
    }
}

private fun sdkName(sdk: Int) = when (sdk) {
    28 -> "9"
    30 -> "11"
    else -> "API $sdk"
}
