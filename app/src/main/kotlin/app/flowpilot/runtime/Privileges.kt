package app.flowpilot.runtime

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.core.content.IntentCompat
import androidx.core.content.PackageManagerCompat
import androidx.core.content.UnusedAppRestrictionsConstants
import app.flowpilot.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * App-wide privileges a flow may depend on. Automate lists them per flow under "Privileges"
 * (video 2026-12-09: show notifications, ignore app hibernation, ignore battery optimizations);
 * the Settings screen shows all of them.
 */
enum class Privilege(@param:StringRes val label: Int, @param:StringRes val help: Int) {
    NOTIFICATIONS(R.string.privilege_notifications, R.string.privilege_notifications_help),
    EXACT_ALARMS(R.string.privilege_exact_alarms, R.string.privilege_exact_alarms_help),
    BATTERY(R.string.privilege_battery, R.string.privilege_battery_help),
    HIBERNATION(R.string.privilege_hibernation, R.string.privilege_hibernation_help),
    OVERLAY(R.string.privilege_overlay, R.string.privilege_overlay_help),
}

object Privileges {
    /** Privileges every running flow profits from (shown on the flow detail screen). */
    val FOR_FLOWS = listOf(Privilege.NOTIFICATIONS, Privilege.HIBERNATION, Privilege.BATTERY)

    /** True if granted, false if not, null if the device has no such restriction. */
    suspend fun status(context: Context, privilege: Privilege): Boolean? = when (privilege) {
        Privilege.NOTIFICATIONS -> context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        Privilege.EXACT_ALARMS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
        } else {
            null
        }
        Privilege.BATTERY -> context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
        Privilege.OVERLAY -> Settings.canDrawOverlays(context)
        Privilege.HIBERNATION -> withContext(Dispatchers.IO) {
            runCatching { PackageManagerCompat.getUnusedAppRestrictionsStatus(context).get() }.getOrNull()
        }?.let { status ->
            when (status) {
                UnusedAppRestrictionsConstants.DISABLED -> true
                UnusedAppRestrictionsConstants.FEATURE_NOT_AVAILABLE, UnusedAppRestrictionsConstants.ERROR -> null
                else -> false
            }
        }
    }

    /** Screen where the user grants (or revokes) the privilege; start it for a result. */
    fun requestIntent(context: Context, privilege: Privilege): Intent {
        val pkg = context.packageName
        return when (privilege) {
            Privilege.NOTIFICATIONS -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
            Privilege.EXACT_ALARMS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$pkg"))
            } else {
                appDetails(pkg)
            }
            Privilege.BATTERY -> if (isIgnoring(context)) {
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            } else {
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$pkg"))
            }
            Privilege.HIBERNATION -> IntentCompat.createManageUnusedAppRestrictionsIntent(context, pkg)
            Privilege.OVERLAY -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$pkg"))
        }
    }

    /** Runtime permission behind a privilege, if any (requested in-app on Android 13+). */
    fun runtimePermission(privilege: Privilege): String? =
        if (privilege == Privilege.NOTIFICATIONS && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.POST_NOTIFICATIONS
        } else {
            null
        }

    private fun isIgnoring(context: Context) =
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    private fun appDetails(pkg: String) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
}
