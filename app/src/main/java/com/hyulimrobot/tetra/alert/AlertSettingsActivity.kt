package com.hyulimrobot.tetra.alert

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.hyulimrobot.tetra.PreferenceHelper
import com.hyulimrobot.tetra.R
import com.hyulimrobot.tetra.SavedServerStore
import com.hyulimrobot.tetra.databinding.ActivityAlertSettingsBinding
import com.hyulimrobot.tetra.databinding.DialogAlertTargetBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

/** 웹 관제(멀티관제·싱글관제)의 알림을 휴대폰 알림으로 받는 설정 */
class AlertSettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivityAlertSettingsBinding
    private lateinit var settings: AlertSettings

    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()
    }

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) Toast.makeText(this, R.string.alert_permission_denied, Toast.LENGTH_LONG).show()
        AlertMonitorService.sync(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAlertSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        settings = AlertSettings(this)
        AlertNotifier(this).ensureChannels()
        applyInsets()

        binding.btnBack.setOnClickListener { finish() }

        binding.switchEnabled.isChecked = settings.enabled
        binding.switchEnabled.setOnCheckedChangeListener { _, checked ->
            settings.enabled = checked
            if (checked) {
                if (settings.targets().isEmpty()) showTargetDialog(null)
                requestNotificationPermissionIfNeeded()
            }
            AlertMonitorService.sync(this)
        }

        when (settings.minSeverity) {
            AlertSeverity.CRITICAL -> binding.rbCritical.isChecked = true
            AlertSeverity.WARNING -> binding.rbWarning.isChecked = true
            AlertSeverity.INFO -> binding.rbInfo.isChecked = true
        }
        binding.rgSeverity.setOnCheckedChangeListener { _, id ->
            settings.minSeverity = when (id) {
                R.id.rb_critical -> AlertSeverity.CRITICAL
                R.id.rb_info -> AlertSeverity.INFO
                else -> AlertSeverity.WARNING
            }
        }

        binding.btnAddTarget.setOnClickListener { showTargetDialog(null) }
        binding.btnTest.setOnClickListener { sendTestNotification() }
        binding.btnBattery.setOnClickListener { requestIgnoreBatteryOptimizations() }
        binding.btnChannels.setOnClickListener {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }

        renderTargets()
    }

    override fun onResume() {
        super.onResume()
        AlertMonitorService.LatestStatus.listener = { runOnUiThread { renderTargets() } }
        binding.btnBattery.isVisible = !isIgnoringBatteryOptimizations()
        renderTargets()
    }

    override fun onPause() {
        AlertMonitorService.LatestStatus.listener = null
        super.onPause()
    }

    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.updatePadding(left = bars.left, top = bars.top, right = bars.right, bottom = bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, binding.root).apply {
            isAppearanceLightStatusBars = !isNight
            isAppearanceLightNavigationBars = !isNight
        }
    }

    // ---------- 대상 목록 ----------

    private fun renderTargets() {
        val targets = settings.targets()
        val status = AlertMonitorService.LatestStatus.byTarget
        binding.listTargets.removeAllViews()
        binding.tvNoTargets.isVisible = targets.isEmpty()
        val pad = (8 * resources.displayMetrics.density).toInt()
        for (t in targets) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, pad, 0, pad)
                setBackgroundResource(android.R.drawable.list_selector_background)
                setOnClickListener { showTargetDialog(t) }
            }
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(TextView(this).apply {
                text = getString(R.string.alert_target_row, t.name, getString(if (t.kind == AlertServerKind.FLEET) R.string.fleet_management else R.string.alert_kind_single))
                setTextColor(getColor(R.color.on_background))
                textSize = 15f
            })
            texts.addView(TextView(this).apply {
                text = "${t.address}\n${statusText(status[t.id])}"
                setTextColor(getColor(R.color.on_surface))
                textSize = 12f
            })
            row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(ImageButton(this).apply {
                setImageResource(android.R.drawable.ic_menu_delete)
                background = null
                contentDescription = getString(R.string.delete)
                setOnClickListener { confirmRemove(t) }
            })
            binding.listTargets.addView(row)
        }
    }

    private fun statusText(s: Pair<AlertConnection.Status, String?>?): String {
        if (!settings.enabled || s == null) return getString(R.string.alert_status_off)
        val (status, error) = s
        val base = getString(
            when (status) {
                AlertConnection.Status.CONNECTING -> R.string.alert_status_connecting
                AlertConnection.Status.CONNECTED -> R.string.alert_status_connected
                AlertConnection.Status.DISCONNECTED -> R.string.alert_status_disconnected
                AlertConnection.Status.AUTH_FAILED -> R.string.alert_status_auth_failed
            }
        )
        return if (error.isNullOrEmpty() || status == AlertConnection.Status.CONNECTED) base else "$base ($error)"
    }

    private fun confirmRemove(t: AlertTarget) {
        AlertDialog.Builder(this)
            .setTitle(t.name)
            .setMessage(R.string.alert_remove_confirm)
            .setPositiveButton(R.string.delete) { _, _ ->
                settings.remove(t.id)
                renderTargets()
                AlertMonitorService.sync(this)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** 서버 추가·고치기. 저장 전에 종류를 알아내고, 멀티관제면 로그인까지 확인한다 */
    @SuppressLint("SetTextI18n")
    private fun showTargetDialog(existing: AlertTarget?) {
        val d = DialogAlertTargetBinding.inflate(LayoutInflater.from(this))
        if (existing != null) {
            d.etAddress.setText(existing.address)
            d.etName.setText(existing.name)
            d.etUsername.setText(existing.username)
            d.etPassword.hint = getString(R.string.alert_target_password_keep)
        } else {
            // 지금 연 웹 관제 주소를 기본으로
            val last = PreferenceHelper.getServerIp(this)
            if (last.isNotEmpty()) {
                d.etAddress.setText(last)
                SavedServerStore(this).load().firstOrNull { it.address == last }?.let { d.etName.setText(it.name) }
            }
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existing == null) R.string.alert_add_target else R.string.alert_edit_target)
            .setView(d.root)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            save.setOnClickListener {
                val address = normalizeAddress(d.etAddress.text.toString())
                if (address == null) {
                    d.tvResult.text = getString(R.string.alert_target_invalid_address)
                    return@setOnClickListener
                }
                val username = d.etUsername.text.toString().trim()
                val password = d.etPassword.text.toString()
                save.isEnabled = false
                d.tvResult.setTextColor(getColor(R.color.on_surface))
                d.tvResult.text = getString(R.string.alert_target_checking)
                lifecycleScope.launch {
                    val error = withContext(Dispatchers.IO) {
                        runCatching { checkAndBuild(existing, address, d.etName.text.toString().trim(), username, password) }
                            .getOrElse { Result.failure(it) }
                    }
                    save.isEnabled = true
                    error.onSuccess { target ->
                        settings.upsert(target)
                        if (!settings.enabled) {
                            settings.enabled = true
                            binding.switchEnabled.isChecked = true
                        }
                        requestNotificationPermissionIfNeeded()
                        AlertMonitorService.sync(this@AlertSettingsActivity)
                        renderTargets()
                        dialog.dismiss()
                    }.onFailure {
                        d.tvResult.setTextColor(getColor(R.color.emergency_stop))
                        d.tvResult.text = it.message ?: it.javaClass.simpleName
                    }
                }
            }
        }
        dialog.show()
    }

    /** 화면 스레드가 아닌 곳에서 부른다 */
    private fun checkAndBuild(existing: AlertTarget?, address: String, name: String, username: String, password: String): Result<AlertTarget> {
        val kind = detectKind(address) ?: return Result.failure(Exception(getString(R.string.alert_target_not_found)))
        val displayName = name.ifEmpty { if (kind == AlertServerKind.FLEET) getString(R.string.fleet_management) else address.substringAfter("://") }
        if (kind == AlertServerKind.SINGLE) {
            return Result.success(AlertTarget(existing?.id ?: UUID.randomUUID().toString(), displayName, address, kind))
        }
        if (username.isEmpty()) return Result.failure(Exception(getString(R.string.alert_target_login_required)))
        val plain = password.ifEmpty { existing?.encryptedPassword?.let(SecretBox::decrypt) ?: "" }
        if (plain.isEmpty()) return Result.failure(Exception(getString(R.string.alert_target_login_required)))
        fleetLogin(address, username, plain)?.let { return Result.failure(Exception(getString(R.string.alert_target_login_failed, it))) }
        return Result.success(
            AlertTarget(existing?.id ?: UUID.randomUUID().toString(), displayName, address, kind, username, SecretBox.encrypt(plain))
        )
    }

    /** 싱글관제는 GET /info 가 JSON, 멀티관제는 GET /api/health 가 {status:'ok'} (MainActivity 의 접속 확인과 같다) */
    private fun detectKind(address: String): AlertServerKind? {
        val base = address.trimEnd('/')
        val info = runCatching {
            http.newCall(Request.Builder().url("$base/info").build()).execute().use { res ->
                res.isSuccessful && runCatching { JSONObject(res.body.string()) }.isSuccess
            }
        }.getOrDefault(false)
        if (info) return AlertServerKind.SINGLE
        val fleet = runCatching {
            http.newCall(Request.Builder().url("$base/api/health").build()).execute().use { res ->
                res.isSuccessful && JSONObject(res.body.string()).optString("status") == "ok"
            }
        }.getOrDefault(false)
        return if (fleet) AlertServerKind.FLEET else null
    }

    /** @return 실패 이유, 성공이면 null */
    private fun fleetLogin(address: String, username: String, password: String): String? {
        val body = JSONObject().put("username", username).put("password", password).toString().toRequestBody("application/json".toMediaType())
        return runCatching {
            http.newCall(Request.Builder().url(address.trimEnd('/') + "/api/auth/login").post(body).build()).execute().use { res ->
                val text = res.body.string()
                if (res.isSuccessful && runCatching { JSONObject(text).optString("token") }.getOrNull()?.isNotEmpty() == true) {
                    null
                } else {
                    runCatching { JSONObject(text).optString("message") }.getOrNull()?.ifEmpty { null } ?: "HTTP ${res.code}"
                }
            }
        }.getOrElse { it.localizedMessage ?: it.javaClass.simpleName }
    }

    /** "192.168.0.10" → "http://192.168.0.10:80". 형식이 틀리면 null */
    private fun normalizeAddress(raw: String): String? {
        var s = raw.trim().trimEnd('/')
        if (s.isEmpty()) return null
        if (!s.contains("://")) s = "http://$s"
        val uri = runCatching { s.toUri() }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.ifEmpty { null } ?: return null
        val port = if (uri.port > 0) uri.port else if (scheme == "https") 443 else 80
        return "$scheme://$host:$port"
    }

    // ---------- 휴대폰 설정 ----------

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun sendTestNotification() {
        requestNotificationPermissionIfNeeded()
        val notifier = AlertNotifier(this)
        if (!notifier.canPost()) return
        val target = settings.targets().firstOrNull()
            ?: AlertTarget("test", getString(R.string.app_name), PreferenceHelper.getServerIp(this).ifEmpty { "http://10.42.0.1:80" }, AlertServerKind.SINGLE)
        notifier.post(
            target,
            AppAlert("app:test", AlertSeverity.CRITICAL, getString(R.string.alert_test_title), getString(R.string.alert_test_body), "/"),
        )
    }

    private fun isIgnoringBatteryOptimizations(): Boolean =
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    /** 절전 때문에 소켓이 끊겨 알림을 놓치지 않도록 배터리 최적화에서 빼 달라고 묻는다 */
    @SuppressLint("BatteryLife")
    private fun requestIgnoreBatteryOptimizations() {
        runCatching {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData("package:$packageName".toUri()))
        }.onFailure {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    companion object {
        fun start(context: Context) {
            context.startActivity(Intent(context, AlertSettingsActivity::class.java))
        }
    }
}
