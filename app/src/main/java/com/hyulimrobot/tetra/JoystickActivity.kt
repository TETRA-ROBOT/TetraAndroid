package com.hyulimrobot.tetra

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.text.InputType
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.hyulimrobot.tetra.databinding.ActivityJoystickBinding
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 웹 관제가 동작하지 않을 때 쓰는 비상용 수동 조작 화면.
 * ROSBridge 에 직접 붙어 조이스틱을 잡고 있는 동안만 100ms 주기로 Twist 를 발행하고,
 * 손을 떼거나 화면을 벗어나면 즉시 0 속도를 보낸다.
 */
class JoystickActivity : AppCompatActivity() {
    private lateinit var binding: ActivityJoystickBinding

    private lateinit var robotIp: String
    private var client: RosBridgeClient? = null
    private var publishJob: Job? = null

    private var speedPercent = 30

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityJoystickBinding.inflate(layoutInflater)
        setContentView(binding.root)

        robotIp = intent.getStringExtra(EXTRA_IP) ?: run {
            finish()
            return
        }

        requestedOrientation = if (PreferenceHelper.getIsLandscape(this)) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
        // 조작 중 화면이 꺼지면 손을 떼지 못한 채로 명령이 끊기므로 화면 유지
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // edge-to-edge 에서 아래쪽 정지 버튼·속도 막대가 내비게이션 바에 가려지지 않도록
        // 화면 전체를 시스템 바·화면 구멍만큼 줄인다 (배경색은 바 뒤까지 그대로 칠해짐)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.updatePadding(left = bars.left, top = bars.top, right = bars.right, bottom = bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, binding.root).apply {
            isAppearanceLightStatusBars = !isNight
            isAppearanceLightNavigationBars = !isNight
        }

        binding.tvTitle.text = getString(R.string.joystick_title, robotIp)
        binding.btnBack.setOnClickListener { finish() }
        binding.btnJoystickSettings.setOnClickListener { showSettingsDialog() }

        speedPercent = PreferenceHelper.getJoystickSpeed(this).coerceIn(MIN_SPEED_PERCENT, 100)
        binding.seekSpeed.progress = speedPercent - MIN_SPEED_PERCENT
        updateSpeedLabel()
        binding.seekSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                speedPercent = progress + MIN_SPEED_PERCENT
                updateSpeedLabel()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                PreferenceHelper.setJoystickSpeed(this@JoystickActivity, speedPercent)
            }
        })

        binding.joystick.onMoveListener = JoystickView.OnMoveListener { _, _, isTouching ->
            if (!isTouching) {
                client?.stop()
                updateVelocityLabel(0.0, 0.0)
            }
        }

        binding.btnStop.setOnClickListener {
            binding.joystick.release()
            client?.stop()
        }

        updateVelocityLabel(0.0, 0.0)
    }

    override fun onStart() {
        super.onStart()
        if (!isFinishing) connect()
    }

    override fun onStop() {
        super.onStop()
        disconnect()
    }

    private fun connect() {
        disconnect()
        val port = PreferenceHelper.getRosbridgePort(this)
        val topic = PreferenceHelper.getCmdVelTopic(this)
        client = RosBridgeClient(robotIp, port, topic) { state, _ ->
            onConnectionStateChanged(state, port, topic)
        }.also { it.connect() }

        publishJob = lifecycleScope.launch {
            while (isActive) {
                val joystick = binding.joystick
                if (joystick.isTouching) {
                    val linear = joystick.normalizedY * MAX_LINEAR * speedPercent / 100.0
                    // 스틱을 오른쪽으로 밀면 우회전(ROS 기준 angular.z 음수)
                    val angular = -joystick.normalizedX * MAX_ANGULAR * speedPercent / 100.0
                    client?.publishVelocity(linear, angular)
                    updateVelocityLabel(linear, angular)
                }
                delay(PUBLISH_INTERVAL_MS)
            }
        }
    }

    private fun disconnect() {
        publishJob?.cancel()
        publishJob = null
        binding.joystick.release()
        client?.close()
        client = null
    }

    private fun onConnectionStateChanged(state: RosBridgeClient.State, port: Int, topic: String) {
        val connected = state == RosBridgeClient.State.CONNECTED
        binding.joystick.isEnabled = connected
        binding.joystick.alpha = if (connected) 1f else 0.4f
        if (!connected) binding.joystick.release()

        binding.tvStatus.text = when (state) {
            RosBridgeClient.State.CONNECTING -> getString(R.string.joystick_status_connecting, robotIp, port)
            RosBridgeClient.State.CONNECTED -> getString(R.string.joystick_status_connected, topic)
            RosBridgeClient.State.DISCONNECTED -> getString(R.string.joystick_status_disconnected)
        }
        binding.tvStatus.setTextColor(
            getColor(if (connected) R.color.primary else R.color.on_surface)
        )
    }

    private fun updateSpeedLabel() {
        binding.tvSpeed.text = getString(R.string.joystick_speed, speedPercent)
    }

    private fun updateVelocityLabel(linear: Double, angular: Double) {
        binding.tvVelocity.text = getString(R.string.joystick_velocity, linear, angular)
    }

    private fun showSettingsDialog() {
        val padding = (20 * resources.displayMetrics.density).toInt()
        val portInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(PreferenceHelper.getRosbridgePort(this@JoystickActivity).toString())
        }
        val topicInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(PreferenceHelper.getCmdVelTopic(this@JoystickActivity))
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, 0)
            addView(TextView(context).apply { setText(R.string.joystick_settings_port) })
            addView(portInput)
            addView(TextView(context).apply { setText(R.string.joystick_settings_topic) })
            addView(topicInput)
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.joystick_settings_title)
            .setView(layout)
            .setPositiveButton(R.string.save) { _, _ ->
                val port = portInput.text.toString().toIntOrNull()
                val topic = topicInput.text.toString().trim()
                if (port == null || port !in 1..65535 || !topic.startsWith("/")) {
                    Toast.makeText(this, R.string.joystick_settings_invalid, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                PreferenceHelper.setRosbridgePort(this, port)
                PreferenceHelper.setCmdVelTopic(this, topic)
                connect()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    companion object {
        private const val EXTRA_IP = "extra_ip"

        private const val PUBLISH_INTERVAL_MS = 100L
        private const val MIN_SPEED_PERCENT = 10

        // 속도 100% 일 때 최대값. Fleet 조그 제한(1.5 m/s, 2.0 rad/s)보다 보수적으로 잡음
        private const val MAX_LINEAR = 1.0   // m/s
        private const val MAX_ANGULAR = 1.5  // rad/s

        fun start(context: Context, ip: String) {
            context.startActivity(
                Intent(context, JoystickActivity::class.java).putExtra(EXTRA_IP, ip)
            )
        }
    }
}
