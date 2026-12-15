package com.ai.phoneagent

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.ai.phoneagent.viewmodel.AutomationViewModel

class AutomationLiveNotification(context: Context) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var active = false
    private var promoted = false
    private var subtitle = ""
    private var lastNotifyElapsedMs = 0L
    private var notifyScheduled = false
    private val refresh = Runnable {
        notifyScheduled = false
        if (active) notifyCurrent(completed = false, immediate = true)
    }

    fun initialize() = createChannel(appContext)

    fun show(allowStandard: Boolean) {
        mainHandler.removeCallbacks(refresh)
        notifyScheduled = false
        active = false
        if (!canPost(appContext)) return
        promoted = canUseLiveUpdate(appContext)
        if (!promoted && !allowStandard) return
        subtitle = appContext.getString(R.string.automation_scene_running)
        active = notifyCurrent(completed = false, immediate = true)
    }

    fun update(hint: String) {
        if (!active || hint.isBlank()) return
        subtitle = hint.take(96)
        notifyCurrent(completed = false)
    }

    fun complete(message: String) {
        mainHandler.removeCallbacks(refresh)
        notifyScheduled = false
        if (!active) return
        active = false
        subtitle = message
        notifyCurrent(completed = true, immediate = true)
    }

    private fun canPost(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        val channel = context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(CHANNEL_ID)
        return channel?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun canUseLiveUpdate(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA || !canPost(context)) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        return runCatching { manager.canPostPromotedNotifications() }
            .getOrElse {
                Log.w(TAG, "canPostPromotedNotifications failed", it)
                false
            }
    }

    private fun createChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.automation_live_channel),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.automation_live_description)
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
        manager.createNotificationChannel(channel)
    }

    private fun notifyCurrent(completed: Boolean, immediate: Boolean = false): Boolean {
        if (!immediate && !shouldNotifyNow(completed)) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val notification = buildNotification(appContext, completed)
        if (!completed && promoted &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
            !notification.hasPromotableCharacteristics()
        ) {
            Log.w(TAG, "notification does not have promotable characteristics")
            return false
        }
        return runCatching {
            NotificationManagerCompat.from(appContext).notify(NOTIFICATION_ID, notification)
            lastNotifyElapsedMs = SystemClock.elapsedRealtime()
            true
        }.getOrElse {
            Log.w(TAG, "notify failed", it)
            false
        }
    }

    private fun shouldNotifyNow(completed: Boolean): Boolean {
        if (completed) return true
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - lastNotifyElapsedMs
        if (elapsed >= MIN_UPDATE_INTERVAL_MS) {
            notifyScheduled = false
            return true
        }
        if (!notifyScheduled) {
            notifyScheduled = true
            mainHandler.postDelayed(refresh, MIN_UPDATE_INTERVAL_MS - elapsed)
        }
        return false
    }

    private fun buildNotification(context: Context, completed: Boolean): Notification {
        val contentIntent =
            PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                    )
                    putExtra(AutomationViewModel.EXTRA_FORCE_TOP_ON_ENTRY, true)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(subtitle)
            .setStyle(NotificationCompat.BigTextStyle().bigText(subtitle))
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setLargeIcon(BitmapFactory.decodeResource(context.resources, R.mipmap.ic_launcher_round))
            .setContentIntent(contentIntent)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setOngoing(!completed)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(0)
            .setVibrate(LongArray(0))
            .setProgress(MAX_PROGRESS, if (completed) MAX_PROGRESS else 0, !completed)
            .setRequestPromotedOngoing(promoted && !completed)
            .setAutoCancel(completed)
            .setTimeoutAfter(if (completed) 3_000L else 0L)
            .build()
    }

    companion object {
        private const val TAG = "AutomationLiveNotification"
        private const val CHANNEL_ID = "automation_live_updates_visible"
        private const val NOTIFICATION_ID = 42026
        private const val MAX_PROGRESS = 100
        private const val MIN_UPDATE_INTERVAL_MS = 900L

    }
}
