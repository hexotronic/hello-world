package app.flowpilot.runtime

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * Help against manufacturers' background restrictions (Settings → Keep running, RESEARCH §8 and
 * §20): the steps per brand and the screens to open. Xiaomi's screens are internal and change
 * between MIUI/HyperOS versions, so each step tries several known screens and falls back to the
 * app info.
 */
object KeepRunning {
    enum class Brand { XIAOMI, SAMSUNG, HUAWEI, ONEPLUS, OTHER }

    /** A screen to open for one step; the first [intents] entry that exists wins. */
    data class Step(val label: String, val intents: List<Intent>)

    fun brand(manufacturer: String = Build.MANUFACTURER, brand: String = Build.BRAND): Brand {
        val names = listOf(manufacturer, brand).map { it.lowercase() }
        return when {
            names.any { it in setOf("xiaomi", "redmi", "poco") } -> Brand.XIAOMI
            names.any { it == "samsung" } -> Brand.SAMSUNG
            names.any { it in setOf("huawei", "honor") } -> Brand.HUAWEI
            names.any { it in setOf("oneplus", "oppo", "realme") } -> Brand.ONEPLUS
            else -> Brand.OTHER
        }
    }

    /** The brand's page on dontkillmyapp.com, the reference both Automate and FlowPilot point to. */
    fun guideUrl(brand: Brand): String = "https://dontkillmyapp.com/" + when (brand) {
        Brand.XIAOMI -> "xiaomi"
        Brand.SAMSUNG -> "samsung"
        Brand.HUAWEI -> "huawei"
        Brand.ONEPLUS -> "oneplus"
        Brand.OTHER -> ""
    }

    fun steps(context: Context, brand: Brand = brand()): List<Step> {
        val pkg = context.packageName
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
        val battery = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        return when (brand) {
            Brand.XIAOMI -> listOf(
                Step(
                    "Autostart: allow FlowPilot",
                    listOf(
                        component("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
                        component("com.miui.securitycenter", "com.miui.appmanager.ApplicationsDetailsActivity")
                            .putExtra("package_name", pkg),
                        details,
                    ),
                ),
                Step(
                    "Battery saver: No restrictions",
                    listOf(
                        component("com.miui.powerkeeper", "com.miui.powerkeeper.ui.hiddenapps.HiddenAppsConfigActivity")
                            .putExtra("package_name", pkg)
                            .putExtra("package_label", "FlowPilot"),
                        component("com.miui.securitycenter", "com.miui.powercenter.PowerSettings"),
                        details,
                    ),
                ),
                Step("Other permissions: Display pop-up windows while running in the background", listOf(
                    Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", pkg),
                    details,
                )),
            )
            Brand.SAMSUNG -> listOf(
                Step("Battery: Unrestricted, and remove FlowPilot from Sleeping apps", listOf(details)),
                Step("Battery optimization: Don't optimize", listOf(battery)),
            )
            Brand.HUAWEI -> listOf(
                Step(
                    "App launch: Manage manually, everything on",
                    listOf(
                        component("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                        details,
                    ),
                ),
            )
            Brand.ONEPLUS -> listOf(
                Step("Battery optimization: Don't optimize", listOf(battery)),
                Step("Battery: allow background activity", listOf(details)),
            )
            Brand.OTHER -> listOf(Step("Battery optimization: Don't optimize", listOf(battery)))
        }
    }

    /** Opens the first screen of [step] that exists; false if none did. */
    fun open(context: Context, step: Step): Boolean {
        for (intent in step.intents) {
            try {
                context.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return true
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
                // an internal screen that isn't exported on this version
            }
        }
        return false
    }

    private fun component(pkg: String, cls: String) = Intent().setComponent(ComponentName(pkg, cls))
}
