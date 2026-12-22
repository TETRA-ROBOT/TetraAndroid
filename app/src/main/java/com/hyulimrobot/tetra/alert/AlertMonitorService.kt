package com.hyulimrobot.tetra.alert

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.hyulimrobot.tetra.LogUtil
import com.hyulimrobot.tetra.R
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 알림 받기를 켜면 계속 도는 서비스. 대상 서버마다 [AlertConnection] 하나를 두고, 받은 알림을 휴대폰 알림으로 띄운다.
 * 서버가 같은 LAN 에 있고 인터넷(FCM)이 없어도 되도록 앱이 직접 소켓을 잡고 있는다.
 */
class AlertMonitorService : Service() {
    private lateinit var settings: AlertSettings
    private lateinit var notifier: AlertNotifier
    private val connections = ArrayList<AlertConnection>()
    private val main = Handler(Looper.getMainLooper())
    /** 로그인 실패를 한 번만 알리려고 */
    private val authFailureNotified = HashSet<String>()

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            main.postDelayed({ connections.forEach { it.reconnectNow() } }, NETWORK_SETTLE_MS)
        }
    }
    private var networkCallbackRegistered = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        settings = AlertSettings(this)
        notifier = AlertNotifier(this).also { it.ensureChannels() }
        goForeground(getString(R.string.alert_service_connecting))
        runCatching {
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 설정을 바꿀 때마다 불린다: 연결을 새로 만든다
        val targets = settings.targets()
        if (!settings.enabled || targets.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        restartConnections(targets)
        return START_STICKY
    }

    override fun onDestroy() {
        connections.forEach { it.stop() }
        connections.clear()
        if (networkCallbackRegistered) {
            runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback) }
        }
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun restartConnections(targets: List<AlertTarget>) {
        connections.forEach { it.stop() }
        connections.clear()
        authFailureNotified.clear()
        val korean = resources.configuration.locales[0].language != "en"
        for (t in targets) {
            val c = AlertConnection(t, settings, http, notifier, korean) { main.post { onStatusChanged() } }
            connections += c
            c.start()
        }
        onStatusChanged()
    }

    private fun onStatusChanged() {
        val total = connections.size
        val connected = connections.count { it.status == AlertConnection.Status.CONNECTED }
        val failed = connections.filter { it.status == AlertConnection.Status.AUTH_FAILED }
        val text = buildString {
            append(getString(R.string.alert_service_status, connected, total))
            if (failed.isNotEmpty()) append(" · ").append(getString(R.string.alert_service_auth_failed, failed.joinToString { it.target.name }))
        }
        notifier.updateServiceNotification(text)
        for (c in failed) {
            if (authFailureNotified.add(c.target.id)) {
                notifier.post(
                    c.target,
                    AppAlert(
                        key = "app:auth",
                        severity = AlertSeverity.WARNING,
                        title = getString(R.string.alert_login_failed_title),
                        body = getString(R.string.alert_login_failed_body, c.lastError ?: ""),
                        openPath = "/",
                    ),
                )
            }
        }
        LatestStatus.update(connections.map { it.target.id to (it.status to it.lastError) }.toMap())
    }

    private fun goForeground(text: String) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        try {
            ServiceCompat.startForeground(this, AlertNotifier.SERVICE_NOTIFICATION_ID, notifier.serviceNotification(text), type)
        } catch (e: Exception) {
            // 백그라운드에서 시작이 막힌 경우 등. 다음에 앱을 열면 다시 시작한다
            LogUtil.e("alert service foreground failed: ${e.localizedMessage}")
            stopSelf()
        }
    }

    /** 설정 화면이 대상별 연결 상태를 보여 주려고 읽는다 */
    object LatestStatus {
        @Volatile var byTarget: Map<String, Pair<AlertConnection.Status, String?>> = emptyMap()
            private set
        var listener: (() -> Unit)? = null

        fun update(map: Map<String, Pair<AlertConnection.Status, String?>>) {
            byTarget = map
            listener?.invoke()
        }
    }

    companion object {
        private const val NETWORK_SETTLE_MS = 1_500L

        /** 설정에 맞게 서비스를 켜거나(연결을 새로 만들거나) 끈다 */
        fun sync(context: Context) {
            val settings = AlertSettings(context)
            val intent = Intent(context, AlertMonitorService::class.java)
            if (settings.enabled && settings.targets().isNotEmpty()) {
                try {
                    ContextCompat.startForegroundService(context, intent)
                } catch (e: Exception) {
                    LogUtil.e("alert service start failed: ${e.localizedMessage}")
                }
            } else {
                context.stopService(intent)
                LatestStatus.update(emptyMap())
            }
        }
    }
}
