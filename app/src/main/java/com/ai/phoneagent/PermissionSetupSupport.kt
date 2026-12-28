package com.ai.phoneagent

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.Toast
import androidx.core.net.toUri
import com.ai.phoneagent.automation.GuidePermissions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Reads Android permission state. A successful settings command or a return
 * from a system panel does not establish that the permission was granted. */
internal object PermissionSetupSupport {
    private const val DETAILS = "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"
    private const val SERVICE = "android.provider.extra.ACCESSIBILITY_SERVICE_COMPONENT_NAME"
    private const val SHIZUKU_REQUEST = 2026

    private fun Context.service() = ComponentName(this, PhoneAgentAccessibilityService::class.java)

    private fun Context.enabledServices() =
        Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').map { it.trim() }.filter { it.isNotEmpty() }

    private fun Context.accessibility(): Boolean =
        Settings.Secure.getInt(contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1 &&
            enabledServices().any { ComponentName.unflattenFromString(it) == service() }

    private fun Context.microphone() =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun read(context: Context) = GuidePermissions(
        accessibility = context.accessibility(),
        overlay = Settings.canDrawOverlays(context),
        microphone = context.microphone(),
        shizuku = if (ShizukuBridge.pingBinder()) ShizukuBridge.hasPermission() else null,
    )

    fun requestShizuku(activity: Activity): Boolean {
        if (!ShizukuBridge.pingBinder() || ShizukuBridge.hasPermission() ||
            !ShizukuBridge.requestPermission(SHIZUKU_REQUEST)
        ) return false
        Toast.makeText(activity, R.string.automation_shizuku_permission_requested, Toast.LENGTH_SHORT).show()
        return true
    }

    fun openAccessibilitySettings(activity: Activity) {
        val service = activity.service()
        val details = Intent(DETAILS).putExtra(Intent.EXTRA_COMPONENT_NAME, service)
        fun open(intent: Intent) = runCatching { activity.startActivity(intent) }.isSuccess
        if (open(Intent(details).putExtra(SERVICE, service))) return
        if (open(Intent(details).putExtra(SERVICE, service.flattenToString()))) return
        activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    fun openOverlaySettings(activity: Activity) {
        activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${activity.packageName}".toUri()))
    }

    fun handleMicPermissionResult(activity: Activity, grantResults: IntArray) {
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED || activity.microphone() ||
            activity.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        ) return
        Toast.makeText(activity, R.string.perm_sheet_microphone_settings_hint, Toast.LENGTH_SHORT).show()
        runCatching {
            activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${activity.packageName}".toUri()))
        }
    }

    private enum class Setup { REQUEST, MANUAL, ATTEMPTED }

    /** Called only by the explicit configure button. A new Shizuku permission
     * request ends this action. The user chooses when to try again. */
    suspend fun guideAll(
        activity: Activity,
        isCurrent: () -> Boolean,
        requestMicPermission: () -> Unit,
        onRefresh: (GuidePermissions) -> Unit,
        onReady: () -> Unit,
    ): Boolean {
        val context = activity.applicationContext
        val result = withContext(Dispatchers.IO) {
            when {
                !ShizukuBridge.pingBinder() -> Setup.MANUAL
                !ShizukuBridge.hasPermission() -> Setup.REQUEST
                else -> {
                    configureMissing(context)
                    Setup.ATTEMPTED
                }
            }
        }
        if (!isCurrent()) return false
        if (result == Setup.REQUEST) return requestShizuku(activity)
        val current = read(activity)
        onRefresh(current)
        when {
            !current.accessibility -> openAccessibilitySettings(activity)
            !current.overlay -> openOverlaySettings(activity)
            !current.microphone -> requestMicPermission()
            else -> {
                if (result == Setup.ATTEMPTED) {
                    Toast.makeText(activity, R.string.perm_sheet_shizuku_success, Toast.LENGTH_SHORT).show()
                }
                onReady()
            }
        }
        return true
    }

    private suspend fun command(vararg args: String): Boolean {
        currentCoroutineContext().ensureActive()
        return runCatching { ShizukuBridge.execResultArgs(args.toList()).exitCode == 0 }.getOrDefault(false)
    }

    /** Shared by the individual chat action and the explicit permission guide. */
    suspend fun enableAccessibility(context: Context): Boolean {
        if (context.accessibility()) return true
        if (!ShizukuBridge.isShizukuAvailable()) return false
        val services = context.enabledServices().toMutableSet()
        val own = context.service()
        if (services.none { ComponentName.unflattenFromString(it) == own }) {
            services.add(own.flattenToString())
            if (!command("settings", "put", "secure", Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    services.joinToString(":"))) return false
        }
        return command("settings", "put", "secure", Settings.Secure.ACCESSIBILITY_ENABLED, "1") &&
            context.accessibility()
    }

    private suspend fun configureMissing(context: Context) {
        if (!enableAccessibility(context)) return
        val pkg = context.packageName
        if (!Settings.canDrawOverlays(context)) {
            command("appops", "set", pkg, "SYSTEM_ALERT_WINDOW", "allow")
            if (!Settings.canDrawOverlays(context)) {
                command("appops", "set", pkg, "android:system_alert_window", "allow")
            }
            if (!Settings.canDrawOverlays(context)) return
        }
        if (!context.microphone()) {
            command("pm", "grant", pkg, Manifest.permission.RECORD_AUDIO)
            if (!context.microphone()) command("appops", "set", pkg, "RECORD_AUDIO", "allow")
        }
    }
}
