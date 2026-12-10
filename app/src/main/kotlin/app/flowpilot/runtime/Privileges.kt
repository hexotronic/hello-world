package app.flowpilot.runtime

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.content.PackageManagerCompat
import androidx.core.content.UnusedAppRestrictionsConstants
import app.flowpilot.R
import app.flowpilot.blocks.ContentPermissions
import app.flowpilot.blocks.PhonePermissions
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.model.Flow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * App-wide privileges a flow may depend on. Automate lists them per flow under "Privileges"
 * (video 2026-12-09: show notifications, ignore app hibernation, ignore battery optimizations);
 * the Settings screen shows all of them.
 */
enum class Privilege(
    @param:StringRes val label: Int,
    @param:StringRes val help: Int,
    /** Runtime permissions behind the privilege; all must be granted. */
    val permissions: List<String> = emptyList(),
) {
    NOTIFICATIONS(R.string.privilege_notifications, R.string.privilege_notifications_help),
    EXACT_ALARMS(R.string.privilege_exact_alarms, R.string.privilege_exact_alarms_help),
    BATTERY(R.string.privilege_battery, R.string.privilege_battery_help),
    HIBERNATION(R.string.privilege_hibernation, R.string.privilege_hibernation_help),
    OVERLAY(R.string.privilege_overlay, R.string.privilege_overlay_help),
    PHONE_CALLS(R.string.privilege_phone_calls, R.string.privilege_phone_calls_help, listOf(PhonePermissions.CALL_PHONE)),
    PHONE_STATE(R.string.privilege_phone_state, R.string.privilege_phone_state_help, listOf(PhonePermissions.READ_PHONE_STATE)),
    CALL_LOG(R.string.privilege_call_log, R.string.privilege_call_log_help, listOf(PhonePermissions.READ_CALL_LOG)),
    ANSWER_CALLS(R.string.privilege_answer_calls, R.string.privilege_answer_calls_help, listOf(PhonePermissions.ANSWER_PHONE_CALLS)),
    SMS(
        R.string.privilege_sms, R.string.privilege_sms_help,
        listOf(PhonePermissions.SEND_SMS, PhonePermissions.RECEIVE_SMS, PhonePermissions.READ_SMS),
    ),
    FILES(R.string.privilege_files, R.string.privilege_files_help, listOf(ContentPermissions.ALL_FILES)),
    WRITE_SETTINGS(R.string.privilege_write_settings, R.string.privilege_write_settings_help, listOf(ContentPermissions.WRITE_SETTINGS)),
    SECURE_SETTINGS(R.string.privilege_secure_settings, R.string.privilege_secure_settings_help, listOf(Manifest.permission.WRITE_SECURE_SETTINGS)),
    DO_NOT_DISTURB(R.string.privilege_dnd, R.string.privilege_dnd_help, listOf(ContentPermissions.NOTIFICATION_POLICY)),
}

object Privileges {
    /** Privileges every running flow profits from (shown on the flow detail screen). */
    val FOR_FLOWS = listOf(Privilege.NOTIFICATIONS, Privilege.HIBERNATION, Privilege.BATTERY)

    /**
     * Privileges a flow needs: [FOR_FLOWS] plus those behind the permissions its blocks declare,
     * as Automate lists only what the flow uses.
     */
    fun forFlow(flow: Flow, registry: BlockRegistry): List<Privilege> {
        val permissions = flow.blocks.flatMap { block -> registry.get(block.type)?.permissions.orEmpty() }
            .mapTo(HashSet()) { it.permission }
        return FOR_FLOWS + Privilege.entries.filter { p -> p.permissions.any { it in permissions } }
    }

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
        Privilege.PHONE_CALLS, Privilege.PHONE_STATE, Privilege.CALL_LOG, Privilege.ANSWER_CALLS, Privilege.SMS,
        Privilege.SECURE_SETTINGS ->
            privilege.permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
        Privilege.FILES -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
        Privilege.WRITE_SETTINGS -> Settings.System.canWrite(context)
        Privilege.DO_NOT_DISTURB -> context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted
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
            // granted with the permission dialog; the app details are the place to revoke them, or to
            // "allow restricted settings" for SMS on sideloaded installs (Android 15+)
            Privilege.PHONE_CALLS, Privilege.PHONE_STATE, Privilege.CALL_LOG, Privilege.ANSWER_CALLS, Privilege.SMS -> appDetails(pkg)
            Privilege.FILES -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$pkg"))
            } else {
                appDetails(pkg)
            }
            Privilege.WRITE_SETTINGS -> Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$pkg"))
            // only grantable over ADB; the help text names the command
            Privilege.SECURE_SETTINGS -> appDetails(pkg)
            Privilege.DO_NOT_DISTURB -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        }
    }

    /** Runtime permissions behind a privilege, requested in-app with the permission dialog. */
    fun runtimePermissions(privilege: Privilege): List<String> = when (privilege) {
        Privilege.NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            emptyList()
        }
        Privilege.FILES -> if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            emptyList()
        }
        // special access, granted on a system settings screen (or over ADB)
        Privilege.WRITE_SETTINGS, Privilege.SECURE_SETTINGS, Privilege.DO_NOT_DISTURB -> emptyList()
        else -> privilege.permissions
    }

    private fun isIgnoring(context: Context) =
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    private fun appDetails(pkg: String) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
}
