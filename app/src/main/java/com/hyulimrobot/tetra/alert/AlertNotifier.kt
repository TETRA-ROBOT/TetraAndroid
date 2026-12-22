package com.hyulimrobot.tetra.alert

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.hyulimrobot.tetra.MainActivity
import com.hyulimrobot.tetra.R

/** 휴대폰 알림 채널과 알림 띄우기·지우기 */
class AlertNotifier(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)
    /** 대상별 최근 소리 낸 시각 (1 분 창) */
    private val recentSounds = HashMap<String, ArrayDeque<Long>>()

    fun ensureChannels() {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannels(
            listOf(
                NotificationChannel(CHANNEL_CRITICAL, context.getString(R.string.alert_channel_critical), NotificationManager.IMPORTANCE_HIGH).apply {
                    enableVibration(true)
                    enableLights(true)
                    lightColor = Color.RED
                },
                NotificationChannel(CHANNEL_WARNING, context.getString(R.string.alert_channel_warning), NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(CHANNEL_INFO, context.getString(R.string.alert_channel_info), NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(CHANNEL_SERVICE, context.getString(R.string.alert_channel_service), NotificationManager.IMPORTANCE_MIN).apply {
                    setShowBadge(false)
                },
            )
        )
    }

    fun canPost(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun post(target: AlertTarget, alert: AppAlert) {
        if (!canPost()) return
        val channel = when (alert.severity) {
            AlertSeverity.CRITICAL -> CHANNEL_CRITICAL
            AlertSeverity.WARNING -> CHANNEL_WARNING
            AlertSeverity.INFO -> CHANNEL_INFO
        }
        val url = target.address.trimEnd('/') + alert.openPath
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_alert)
            .setContentTitle(alert.title)
            .setContentText(alert.body)
            .setSubText(target.name)
            .setStyle(NotificationCompat.BigTextStyle().bigText(alert.body))
            .setPriority(if (alert.severity == AlertSeverity.CRITICAL) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_ALARM.takeIf { alert.severity == AlertSeverity.CRITICAL } ?: NotificationCompat.CATEGORY_STATUS)
            .setColor(context.getColor(if (alert.severity == AlertSeverity.CRITICAL) R.color.emergency_stop else R.color.primary))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            // 켜졌다 꺼졌다 하는 오류가 휴대폰을 계속 울리지 않게 대상마다 1 분에 몇 번까지만 소리를 낸다
            .setSilent(!takeSoundSlot(target.id))
            .setGroup(GROUP_PREFIX + target.id)
            .setContentIntent(openIntent(url, notificationId(target, alert.key)))
            .build()
        @Suppress("MissingPermission")
        manager.notify(notificationId(target, alert.key), notification)
    }

    fun cancel(target: AlertTarget, key: String) {
        manager.cancel(notificationId(target, key))
    }

    /** 앞에 계속 떠 있는 감시 알림 */
    fun serviceNotification(text: String): Notification =
        NotificationCompat.Builder(context, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_stat_alert)
            .setContentTitle(context.getString(R.string.alert_service_title))
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(
                PendingIntent.getActivity(
                    context, 0, Intent(context, AlertSettingsActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            )
            .build()

    fun updateServiceNotification(text: String) {
        if (!canPost()) return
        @Suppress("MissingPermission")
        manager.notify(SERVICE_NOTIFICATION_ID, serviceNotification(text))
    }

    private fun openIntent(url: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(MainActivity.ACTION_OPEN_URL)
            .putExtra(MainActivity.EXTRA_OPEN_URL, url)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    @Synchronized
    private fun takeSoundSlot(targetId: String): Boolean {
        val now = System.currentTimeMillis()
        val times = recentSounds.getOrPut(targetId) { ArrayDeque() }
        while (times.isNotEmpty() && now - times.first() >= 60_000L) times.removeFirst()
        if (times.size >= SOUNDS_PER_MINUTE) return false
        times.addLast(now)
        return true
    }

    private fun notificationId(target: AlertTarget, key: String) = (target.id + "|" + key).hashCode()

    companion object {
        const val CHANNEL_CRITICAL = "alerts_critical"
        const val CHANNEL_WARNING = "alerts_warning"
        const val CHANNEL_INFO = "alerts_info"
        const val CHANNEL_SERVICE = "alert_service"
        const val SERVICE_NOTIFICATION_ID = 0x7E7A
        private const val GROUP_PREFIX = "tetra.alerts."
        /** 멀티관제 웹 푸시(PUSH_PER_MINUTE)와 같은 값 */
        private const val SOUNDS_PER_MINUTE = 6
    }
}
