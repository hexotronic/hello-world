package app.flowpilot.runtime

import android.Manifest
import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.NotificationManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.content.PackageManagerCompat
import androidx.core.content.UnusedAppRestrictionsConstants
import app.flowpilot.R
import app.flowpilot.blocks.AccessibilityPermissions
import app.flowpilot.blocks.AppPermissions
import app.flowpilot.blocks.BluetoothPermissions
import app.flowpilot.blocks.CameraPermissions
import app.flowpilot.blocks.ContentPermissions
import app.flowpilot.blocks.MediaPermissions
import app.flowpilot.blocks.PersonalPermissions
import app.flowpilot.blocks.PhonePermissions
import app.flowpilot.blocks.PrivilegedPermissions
import app.flowpilot.blocks.PrivilegedState
import app.flowpilot.blocks.ScreeningPermissions
import app.flowpilot.blocks.SensorPermissions
import app.flowpilot.blocks.SoundPermissions
import app.flowpilot.blocks.android.FlowPilotAccessibilityService
import app.flowpilot.blocks.android.FlowPilotAdminReceiver
import app.flowpilot.blocks.android.FlowPilotButtonService
import app.flowpilot.blocks.android.FlowPilotScreeningService
import app.flowpilot.blocks.android.MediaListenerService
import app.flowpilot.blocks.android.OwnPrivilegedService
import app.flowpilot.blocks.android.ShizukuAccess
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.model.Flow
import app.flowpilot.ui.privileged.PrivilegedSetupActivity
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
    OVERLAY(R.string.privilege_overlay, R.string.privilege_overlay_help, listOf(AppPermissions.OVERLAY)),
    USAGE(R.string.privilege_usage, R.string.privilege_usage_help, listOf(AppPermissions.USAGE_STATS)),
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
    ACTIVITY(R.string.privilege_activity, R.string.privilege_activity_help, listOf(SensorPermissions.ACTIVITY_RECOGNITION)),
    HEART_RATE(R.string.privilege_heart_rate, R.string.privilege_heart_rate_help, listOf(SensorPermissions.READ_HEART_RATE)),
    LOCATION(R.string.privilege_location, R.string.privilege_location_help, listOf(SensorPermissions.FINE_LOCATION)),
    RECORD_AUDIO(R.string.privilege_record_audio, R.string.privilege_record_audio_help, listOf(MediaPermissions.RECORD_AUDIO)),
    CAMERA(R.string.privilege_camera, R.string.privilege_camera_help, listOf(CameraPermissions.CAMERA)),
    CALENDAR(
        R.string.privilege_calendar, R.string.privilege_calendar_help,
        listOf(PersonalPermissions.READ_CALENDAR, PersonalPermissions.WRITE_CALENDAR),
    ),
    CONTACTS(R.string.privilege_contacts, R.string.privilege_contacts_help, listOf(PersonalPermissions.READ_CONTACTS)),
    BACKGROUND_LOCATION(
        R.string.privilege_background_location, R.string.privilege_background_location_help,
        listOf(SensorPermissions.BACKGROUND_LOCATION),
    ),
    BLUETOOTH_CONNECT(R.string.privilege_bt_connect, R.string.privilege_bt_connect_help, listOf(BluetoothPermissions.CONNECT)),
    BLUETOOTH_SCAN(R.string.privilege_bt_scan, R.string.privilege_bt_scan_help, listOf(BluetoothPermissions.SCAN)),
    LOCAL_NETWORK(R.string.privilege_local_network, R.string.privilege_local_network_help, listOf(Manifest.permission.ACCESS_LOCAL_NETWORK)),
    PRIVILEGED(R.string.privilege_privileged, R.string.privilege_privileged_help, listOf(PrivilegedPermissions.SHIZUKU)),
    NOTIFICATION_ACCESS(
        R.string.privilege_notification_access, R.string.privilege_notification_access_help,
        listOf(SoundPermissions.NOTIFICATION_LISTENER),
    ),
    ACCESSIBILITY(R.string.privilege_accessibility, R.string.privilege_accessibility_help, listOf(AccessibilityPermissions.SERVICE)),
    ACCESSIBILITY_BUTTON(
        R.string.privilege_accessibility_button, R.string.privilege_accessibility_button_help,
        listOf(AccessibilityPermissions.BUTTON),
    ),
    DEVICE_ADMIN(R.string.privilege_device_admin, R.string.privilege_device_admin_help, listOf(AccessibilityPermissions.DEVICE_ADMIN)),
    CALL_SCREENING(R.string.privilege_call_screening, R.string.privilege_call_screening_help, listOf(ScreeningPermissions.ROLE)),
    LIVE_UPDATES(R.string.privilege_live_updates, R.string.privilege_live_updates_help),
}

object Privileges {
    /** Android 16: live updates (promoted notifications). */
    private const val LIVE_UPDATES_SDK = 36

    /** Android 17: the local network needs a permission. */
    private const val LOCAL_NETWORK_SDK = 37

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
        Privilege.USAGE -> usageAccess(context)
        Privilege.PHONE_CALLS, Privilege.PHONE_STATE, Privilege.CALL_LOG, Privilege.ANSWER_CALLS, Privilege.SMS,
        Privilege.SECURE_SETTINGS, Privilege.RECORD_AUDIO, Privilege.CAMERA, Privilege.CALENDAR, Privilege.CONTACTS ->
            privilege.permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
        Privilege.FILES -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
        Privilege.WRITE_SETTINGS -> Settings.System.canWrite(context)
        Privilege.DO_NOT_DISTURB -> context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted
        Privilege.ACTIVITY, Privilege.BACKGROUND_LOCATION -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            granted(context, privilege.permissions)
        } else {
            null
        }
        Privilege.HEART_RATE, Privilege.LOCATION -> granted(context, runtimePermissions(privilege))
        // runtime permissions since Android 12; before, connecting needs nothing and scanning the location
        Privilege.BLUETOOTH_CONNECT -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) granted(context, privilege.permissions) else null
        Privilege.BLUETOOTH_SCAN -> granted(context, runtimePermissions(privilege))
        Privilege.PRIVILEGED -> OwnPrivilegedService.binder() != null || ShizukuAccess.state(context) == PrivilegedState.READY
        Privilege.LOCAL_NETWORK -> if (Build.VERSION.SDK_INT >= LOCAL_NETWORK_SDK) granted(context, privilege.permissions) else null
        Privilege.NOTIFICATION_ACCESS -> MediaListenerService.enabled(context)
        Privilege.ACCESSIBILITY -> FlowPilotAccessibilityService.enabled(context)
        Privilege.ACCESSIBILITY_BUTTON -> FlowPilotButtonService.enabled(context)
        Privilege.DEVICE_ADMIN -> FlowPilotAdminReceiver.active(context)
        Privilege.CALL_SCREENING -> FlowPilotScreeningService.roleHeld(context)
        // the permission is granted at install; the user can switch live updates off per app
        Privilege.LIVE_UPDATES -> if (Build.VERSION.SDK_INT >= LIVE_UPDATES_SDK) {
            NotificationManagerCompat.from(context).canPostPromotedNotifications()
        } else {
            null
        }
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

    /**
     * Screen where the user grants (or revokes) the privilege; start it for a result. Null if there
     * is none.
     */
    fun requestIntent(context: Context, privilege: Privilege): Intent? {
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
            // the app's own page needs Android 10; before, the list of all apps
            Privilege.USAGE -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$pkg"))
            } else {
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
            }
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
            // Android 11+ grants "allow all the time" only on the app's location settings
            Privilege.ACTIVITY, Privilege.HEART_RATE, Privilege.LOCATION, Privilege.BACKGROUND_LOCATION,
            Privilege.BLUETOOTH_CONNECT, Privilege.BLUETOOTH_SCAN, Privilege.RECORD_AUDIO, Privilege.CAMERA,
            Privilege.CALENDAR, Privilege.CONTACTS -> appDetails(pkg)
            Privilege.LOCAL_NETWORK -> appDetails(pkg)
            Privilege.PRIVILEGED -> Intent(context, PrivilegedSetupActivity::class.java)
            // the app's own switch needs Android 11; before, the list of all listeners
            Privilege.NOTIFICATION_ACCESS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    MediaListenerService.component(context).flattenToString(),
                )
            } else {
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            }
            // both services are switched on in the system's accessibility list
            Privilege.ACCESSIBILITY, Privilege.ACCESSIBILITY_BUTTON -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            // activation dialog; once active, it is removed under Security → Device admin apps
            // the system's role dialog; once held, it is changed under Default apps → Caller ID & spam app
            Privilege.CALL_SCREENING -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val roles = context.getSystemService(android.app.role.RoleManager::class.java)
                if (FlowPilotScreeningService.roleHeld(context) == true) {
                    Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
                } else {
                    roles.createRequestRoleIntent(android.app.role.RoleManager.ROLE_CALL_SCREENING)
                }
            } else {
                appDetails(pkg)
            }
            Privilege.LIVE_UPDATES -> if (Build.VERSION.SDK_INT >= LIVE_UPDATES_SDK) {
                Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
            } else {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
            }
            Privilege.DEVICE_ADMIN -> if (FlowPilotAdminReceiver.active(context)) {
                Intent(Settings.ACTION_SECURITY_SETTINGS)
            } else {
                Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                    .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, FlowPilotAdminReceiver.component(context))
                    .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, context.getString(R.string.privilege_device_admin_explanation))
            }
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
        Privilege.LOCAL_NETWORK -> if (Build.VERSION.SDK_INT >= LOCAL_NETWORK_SDK) privilege.permissions else emptyList()
        Privilege.ACTIVITY -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) privilege.permissions else emptyList()
        // the health permission replaced BODY_SENSORS for heart rate on Android 16
        Privilege.HEART_RATE -> listOf(if (Build.VERSION.SDK_INT >= 36) SensorPermissions.READ_HEART_RATE else Manifest.permission.BODY_SENSORS)
        Privilege.LOCATION -> listOf(SensorPermissions.COARSE_LOCATION, SensorPermissions.FINE_LOCATION)
        // a separate request after the location; Android 11+ only offers it in the settings
        Privilege.BACKGROUND_LOCATION -> if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) privilege.permissions else emptyList()
        Privilege.BLUETOOTH_CONNECT -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) privilege.permissions else emptyList()
        Privilege.BLUETOOTH_SCAN -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            privilege.permissions
        } else {
            listOf(SensorPermissions.COARSE_LOCATION, SensorPermissions.FINE_LOCATION)
        }
        // special access, granted on a system settings screen (or over ADB)
        Privilege.WRITE_SETTINGS, Privilege.SECURE_SETTINGS, Privilege.DO_NOT_DISTURB, Privilege.PRIVILEGED,
        Privilege.OVERLAY, Privilege.USAGE, Privilege.NOTIFICATION_ACCESS, Privilege.ACCESSIBILITY,
        Privilege.ACCESSIBILITY_BUTTON, Privilege.DEVICE_ADMIN, Privilege.CALL_SCREENING, Privilege.LIVE_UPDATES -> emptyList()
        else -> privilege.permissions
    }

    private fun usageAccess(context: Context): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun granted(context: Context, permissions: List<String>) =
        permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    private fun isIgnoring(context: Context) =
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    private fun appDetails(pkg: String) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
}
