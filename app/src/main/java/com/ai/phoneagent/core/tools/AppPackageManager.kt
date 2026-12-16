package com.ai.phoneagent.core.tools

import android.content.Context
import android.util.Log
import com.ai.phoneagent.core.automation.alarm.systemClockPackage
import com.ai.phoneagent.core.cache.MillisClock

/** Android only looks up local labels and verifies launchability. Alias selection belongs to Rust. */
class AppPackageManager(private val clock: MillisClock = MillisClock.SYSTEM) {
    internal data class Labels(
        val packages: Map<String, String?> = emptyMap(),
        val updated: Long = 0L,
    ) {
        fun exact(name: String, pin: String? = null): String? {
            val key = name.trim().lowercase()
            if (key.isEmpty()) return null
            // Null in the index means at least two different packages use that label.
            if (key in packages && packages[key] == null) return null
            return pin ?: packages[key]
        }
    }

    @Volatile internal var labels = Labels()
        private set

    @Synchronized
    internal fun refresh(context: Context): Boolean {
        val now = clock.nowMillis()
        if (labels.packages.isNotEmpty() && now - labels.updated in 0 until 300_000L) return true
        return try {
            val pm = context.packageManager
            val index = mutableMapOf<String, String?>()
            for (app in pm.getInstalledApplications(0)) {
                val name = pm.getApplicationLabel(app).toString().trim().lowercase()
                if (name.isEmpty()) continue
                index[name] = if (name in index && index[name] != app.packageName) null else app.packageName
            }
            labels = Labels(index, now)
            true
        } catch (e: RuntimeException) {
            // Never authorize a label from a stale or partially built index.
            Log.e("AppPackageManager", "应用列表读取失败", e)
            false
        }
    }

    internal fun resolve(context: Context, kind: String, app: String, pin: String?): String {
        val pkg = when (kind) {
            "package" -> app
            "clock" -> context.systemClockPackage()
            "label" -> if (refresh(context)) labels.exact(app, pin) else null
            else -> null
        }
        if (pkg.isNullOrBlank() || pkg == context.packageName) return ""
        return try {
            val component = context.packageManager.getLaunchIntentForPackage(pkg)?.component
            if (component?.packageName == pkg) pkg else ""
        } catch (_: RuntimeException) {
            ""
        }
    }
}
