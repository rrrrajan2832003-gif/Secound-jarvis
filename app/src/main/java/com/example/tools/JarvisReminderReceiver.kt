package com.example.tools

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.runtime.JarvisRuntime

private const val TAG = "JarvisReminderReceiver"
private const val REMINDER_CHANNEL_ID = "jarvis_reminders_channel"

class JarvisReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val task = intent.getStringExtra(EXTRA_TASK)?.trim().orEmpty()
        if (task.isBlank()) return
        val reminderId = intent.getIntExtra(EXTRA_REMINDER_ID, (System.currentTimeMillis() % 100000).toInt())

        Log.i(TAG, "Reminder alarm fired: $task")
        val pendingResult = goAsync()

        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = runCatching {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Jarvis:ReminderWake")?.apply {
                acquire(10_000L)
            }
        }.getOrNull()

        try {
            showReminderNotification(context, reminderId, task)
            JarvisRuntime.getInstance(context.applicationContext).onReminderTriggered(task) {
                runCatching {
                    if (wakeLock?.isHeld == true) wakeLock.release()
                }
                runCatching { pendingResult.finish() }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to handle reminder", e)
            runCatching {
                if (wakeLock?.isHeld == true) wakeLock.release()
            }
            runCatching { pendingResult.finish() }
        }
    }

    private fun showReminderNotification(context: Context, notificationId: Int, task: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                REMINDER_CHANNEL_ID,
                "J.A.R.V.I.S. Reminders",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                enableVibration(true)
            }
            nm.createNotificationChannel(channel)
        }

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, REMINDER_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("J.A.R.V.I.S. Reminder")
            .setContentText(task)
            .setStyle(NotificationCompat.BigTextStyle().bigText(task))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .build()

        runCatching { nm.notify(notificationId, notification) }
            .onFailure { Log.w(TAG, "Notification permission missing or notify failed", it) }
    }

    companion object {
        const val ACTION_REMINDER = "com.example.action.JARVIS_REMINDER"
        const val EXTRA_TASK = "extra_reminder_task"
        const val EXTRA_REMINDER_ID = "extra_reminder_id"

        fun schedule(context: Context, task: String, delayMinutes: Int): Long {
            val appCtx = context.applicationContext
            val safeMinutes = delayMinutes.coerceAtLeast(1)
            val triggerAtMillis = System.currentTimeMillis() + safeMinutes * 60_000L
            val reminderId = (System.currentTimeMillis() and 0x7FFFFFFF).toInt()

            val intent = Intent(appCtx, JarvisReminderReceiver::class.java).apply {
                action = ACTION_REMINDER
                putExtra(EXTRA_TASK, task)
                putExtra(EXTRA_REMINDER_ID, reminderId)
            }
            val pendingIntent = PendingIntent.getBroadcast(
                appCtx,
                reminderId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                ?: throw IllegalStateException("AlarmManager unavailable.")

            val canUseExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                alarmManager.canScheduleExactAlarms()
            } else {
                true
            }

            if (canUseExact) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
            }
            return triggerAtMillis
        }
    }
}
