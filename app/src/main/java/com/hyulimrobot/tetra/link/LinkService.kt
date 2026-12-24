package com.hyulimrobot.tetra.link

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.hyulimrobot.tetra.LogUtil
import com.hyulimrobot.tetra.MainActivity
import com.hyulimrobot.tetra.R

/** USB·블루투스로 붙어 있는 동안 앱을 살려 두는 포그라운드 서비스. 연결 자체는 [LinkController] 가 쥔다 */
class LinkService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.link_channel), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) }
        )
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), type)
        } catch (e: Exception) {
            LogUtil.e("link service foreground failed: ${e.localizedMessage}")
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // startForeground 를 부르기 전에 멈추면 앱이 죽으므로, 그 사이 끝난 연결은 여기서 정리한다
        if (!wanted) stopSelf()
        return START_NOT_STICKY
    }

    /** 최근 앱 목록에서 밀어 닫으면 연결도 끝낸다 */
    override fun onTaskRemoved(rootIntent: Intent?) {
        LinkController.deactivate()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    private fun notification(): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_alert)
            .setContentTitle(getString(R.string.link_service_title))
            .setContentText(getString(R.string.link_service_text))
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0,
                    Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            )
            .build()

    companion object {
        private const val CHANNEL = "link_service"
        private const val NOTIFICATION_ID = 0x7E7B
        private var instance: LinkService? = null
        private var wanted = false

        /** 화면 스레드에서 부른다. 백그라운드라 시작이 막히면 다음에 화면이 보일 때 다시 부른다 */
        fun setRunning(context: Context, run: Boolean) {
            wanted = run
            if (!run) {
                instance?.stopSelf()
            } else if (instance == null) {
                try {
                    ContextCompat.startForegroundService(context, Intent(context, LinkService::class.java))
                } catch (e: Exception) {
                    LogUtil.e("link service start failed: ${e.localizedMessage}")
                }
            }
        }
    }
}
