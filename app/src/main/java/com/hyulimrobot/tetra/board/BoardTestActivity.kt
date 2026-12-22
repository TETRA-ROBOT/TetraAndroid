package com.hyulimrobot.tetra.board

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.SeekBar
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.hyulimrobot.tetra.LogUtil
import com.hyulimrobot.tetra.R
import com.hyulimrobot.tetra.board.BoardProtocol.Board
import com.hyulimrobot.tetra.board.BoardProtocol.ReplyKind
import com.hyulimrobot.tetra.databinding.ActivityBoardTestBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.min

/**
 * USB-RS232 변환기로 구동보드·전원보드에 직접 붙어 명령을 시험하는 화면.
 * 프로토콜은 tetra_integration 의 tetra_wheel_driver / tetra_power_driver 와 같다 ([BoardProtocol]).
 */
class BoardTestActivity : AppCompatActivity() {
    private lateinit var binding: ActivityBoardTestBinding
    private lateinit var usbManager: UsbManager

    /** 보드와의 주고받기는 모두 이 한 스레드에서 (명령이 섞이지 않게) */
    private val serialExecutor = Executors.newSingleThreadExecutor()
    private val serialDispatcher = serialExecutor.asCoroutineDispatcher()

    private var drivers: List<UsbSerialDriver> = emptyList()
    private var link: BoardLink? = null
    private var connectedBoard: Board? = null
    private var connectedDeviceId = -1

    private var pollJob: Job? = null
    private var motionJob: Job? = null
    /** 왕복 반복 시험 */
    private var shuttleJob: Job? = null
    /** 반복 시험을 밖에서 멈출 때 기록에 남길 까닭 */
    private var shuttleCancelReason: String? = null
    /** 이 화면에서 서보를 켰는지 (나갈 때 끄기 위해) */
    private var motorArmed = false
    private var speedMmPerSec = DEFAULT_SPEED

    private val logLines = ArrayDeque<String>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val selectedBoard: Board
        get() = if (binding.rbPower.isChecked) Board.POWER else Board.DRIVE

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (granted && device != null) {
                        drivers.firstOrNull { it.device.deviceId == device.deviceId }?.let { connect(it) }
                    } else {
                        appendLog(getString(R.string.board_permission_denied))
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> refreshDevices()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    if (link != null && (device == null || device.deviceId == connectedDeviceId)) {
                        appendLog(getString(R.string.board_detached))
                        disconnect(sendSafeStop = false)
                    }
                    refreshDevices()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityBoardTestBinding.inflate(layoutInflater)
        setContentView(binding.root)
        usbManager = getSystemService(USB_SERVICE) as UsbManager
        // 구동 시험 중 화면이 꺼지면 버튼을 뗀 것을 알 수 없으므로 켜 둔다
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyInsets()

        binding.btnBack.setOnClickListener { finish() }
        binding.btnRefresh.setOnClickListener { refreshDevices() }
        binding.btnConnect.setOnClickListener { if (link == null) requestConnect() else disconnect(sendSafeStop = true) }
        binding.rgBoard.setOnCheckedChangeListener { _, _ ->
            if (link != null) disconnect(sendSafeStop = true)
            updateBoardUi()
        }
        binding.switchPoll.setOnCheckedChangeListener { _, checked -> if (checked) startPolling() else stopPolling() }
        binding.btnClearLog.setOnClickListener {
            logLines.clear()
            binding.tvLog.text = ""
        }

        binding.etCommand.doAfterTextChanged { updatePreview() }
        binding.cbHex.setOnCheckedChangeListener { _, _ -> updatePreview() }
        binding.btnSend.setOnClickListener { sendCustom() }
        binding.etCommand.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendCustom()
                true
            } else false
        }

        setupMotion()
        setupShuttle()
        updateBoardUi()
        updateConnectionUi()

        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(this, usbReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        refreshDevices()
    }

    override fun onStop() {
        super.onStop()
        // 다른 화면으로 가면 움직임을 멈춘다 (연결은 유지)
        stopShuttle(getString(R.string.board_shuttle_reason_left_screen))
        stopMotion()
        binding.switchPoll.isChecked = false
    }

    override fun onDestroy() {
        unregisterReceiver(usbReceiver)
        disconnect(sendSafeStop = true)
        serialExecutor.shutdown()
        super.onDestroy()
    }

    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime()
            )
            v.updatePadding(left = bars.left, top = bars.top, right = bars.right, bottom = bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, binding.root).apply {
            isAppearanceLightStatusBars = !isNight
            isAppearanceLightNavigationBars = !isNight
        }
    }

    // ---------- 연결 ----------

    private fun refreshDevices() {
        drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
        val labels = if (drivers.isEmpty()) {
            listOf(getString(R.string.board_no_device))
        } else {
            drivers.map { d ->
                val dev = d.device
                "${d.javaClass.simpleName.removeSuffix("SerialDriver")} · %04X:%04X · ${dev.productName ?: dev.deviceName}"
                    .format(dev.vendorId, dev.productId)
            }
        }
        binding.spinnerDevice.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        updateConnectionUi()
    }

    private fun requestConnect() {
        val driver = drivers.getOrNull(binding.spinnerDevice.selectedItemPosition)
        if (driver == null) {
            appendLog(getString(R.string.board_no_device))
            return
        }
        if (usbManager.hasPermission(driver.device)) {
            connect(driver)
            return
        }
        // 안드로이드 12+ 는 권한 결과(EXTRA_PERMISSION_GRANTED)를 채우려면 변경 가능한 PendingIntent 여야 한다
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(packageName)
        usbManager.requestPermission(driver.device, PendingIntent.getBroadcast(this, 0, intent, flags))
    }

    private fun connect(driver: UsbSerialDriver) {
        if (link != null) return
        val connection = usbManager.openDevice(driver.device)
        if (connection == null) {
            appendLog(getString(R.string.board_open_failed, "openDevice"))
            return
        }
        val board = selectedBoard
        val newLink = BoardLink(driver.ports.first(), connection)
        lifecycleScope.launch {
            val error = withContext(serialDispatcher) { runCatching { newLink.open() }.exceptionOrNull() }
            if (error != null) {
                newLink.close()
                connection.close()
                appendLog(getString(R.string.board_open_failed, error.localizedMessage ?: error.javaClass.simpleName))
                return@launch
            }
            link = newLink
            connectedBoard = board
            connectedDeviceId = driver.device.deviceId
            appendLog(getString(R.string.board_connected_log, boardName(board), BoardProtocol.BAUD_RATE))
            updateConnectionUi()
            // 붙자마자 판을 물어 보드 종류가 맞는지 확인한다
            send("VR")
        }
    }

    /** @param sendSafeStop 이 화면에서 서보를 켰으면 정지·서보 끄기를 보내고 닫는다 */
    private fun disconnect(sendSafeStop: Boolean) {
        val current = link ?: return
        stopShuttle(getString(R.string.board_shuttle_reason_disconnected))
        stopMotion()
        pollJob?.cancel()
        pollJob = null
        binding.switchPoll.isChecked = false
        val armed = motorArmed && connectedBoard == Board.DRIVE
        link = null
        connectedBoard = null
        connectedDeviceId = -1
        motorArmed = false
        serialExecutor.execute {
            if (sendSafeStop && armed) {
                runCatching {
                    current.exchange(BoardProtocol.velocityCommand(0, 0), ReplyKind.VELOCITY)
                    current.exchange(BoardProtocol.frame("DB00"), ReplyKind.ASCII)
                }
            }
            current.close()
        }
        if (!isDestroyed) {
            appendLog(getString(R.string.board_disconnected))
            updateConnectionUi()
        }
    }

    private fun updateConnectionUi() {
        val connected = link != null
        binding.btnConnect.text = getString(if (connected) R.string.board_disconnect else R.string.board_connect)
        binding.btnConnect.isEnabled = connected || drivers.isNotEmpty()
        binding.tvConnection.text = if (connected) {
            getString(R.string.board_connected, boardName(connectedBoard!!))
        } else {
            getString(R.string.board_disconnected)
        }
        binding.spinnerDevice.isEnabled = !connected
        binding.switchPoll.isEnabled = connected
        binding.btnSend.isEnabled = connected
        for (i in 0 until binding.chipsQuick.childCount) binding.chipsQuick.getChildAt(i).isEnabled = connected
        val driveConnected = connected && connectedBoard == Board.DRIVE
        val shuttleRunning = shuttleJob != null
        listOf(binding.btnArm, binding.btnForward, binding.btnBackward, binding.btnLeft, binding.btnRight)
            .forEach { it.isEnabled = driveConnected && !shuttleRunning }
        binding.btnStop.isEnabled = driveConnected
        binding.btnShuttle.isEnabled = driveConnected
        binding.btnShuttle.text = getString(if (shuttleRunning) R.string.board_shuttle_stop else R.string.board_shuttle_start)
        listOf(binding.seekSpeed, binding.etShuttleDistance, binding.etShuttlePause, binding.etShuttleCycles)
            .forEach { it.isEnabled = !shuttleRunning }
    }

    private fun boardName(board: Board) = getString(if (board == Board.DRIVE) R.string.board_drive else R.string.board_power)

    // ---------- 빠른 명령 ----------

    private data class Quick(val command: String, val label: Int, val confirm: Boolean = false)

    private val driveQuick = listOf(
        Quick("VR", R.string.board_q_version),
        Quick("AA", R.string.board_q_alarm),
        Quick("AC1", R.string.board_q_odometry),
        Quick("AC0", R.string.board_q_encoder),
        Quick("XL6", R.string.board_q_accel),
        Quick("CG", R.string.board_q_clear_error),
        Quick("CZ11", R.string.board_q_velocity_mode),
        Quick("DB11", R.string.board_q_servo_on, confirm = true),
        Quick("DB00", R.string.board_q_servo_off),
        Quick("CX0;0;0", R.string.board_q_reset_odometry),
    )

    private val powerQuick = listOf(
        Quick("VR", R.string.board_q_version),
        Quick("PQ", R.string.board_q_power_status),
        Quick("PD", R.string.board_q_power_data),
        Quick("PI", R.string.board_q_gpio),
        Quick("PB", R.string.board_q_bumper),
        Quick("PR", R.string.board_q_params),
        Quick("PC1", R.string.board_q_charge_on),
        Quick("PC0", R.string.board_q_charge_off),
        Quick("PS1", R.string.board_q_sonar_on),
        Quick("PS0", R.string.board_q_sonar_off),
        Quick("PM1", R.string.board_q_motor_power_on, confirm = true),
        Quick("PM0", R.string.board_q_motor_power_off),
    )

    private fun updateBoardUi() {
        val board = selectedBoard
        binding.sectionMotion.isVisible = board == Board.DRIVE
        binding.chipsQuick.removeAllViews()
        val list = if (board == Board.DRIVE) driveQuick else powerQuick
        for (q in list) {
            val chip = Chip(this).apply {
                text = "${q.command} · ${getString(q.label)}"
                isEnabled = link != null
                setOnClickListener {
                    if (q.confirm) {
                        AlertDialog.Builder(this@BoardTestActivity)
                            .setTitle(q.command)
                            .setMessage(R.string.board_confirm_actuate)
                            .setPositiveButton(R.string.board_send) { _, _ -> sendQuick(q.command) }
                            .setNegativeButton(R.string.cancel, null)
                            .show()
                    } else {
                        sendQuick(q.command)
                    }
                }
            }
            binding.chipsQuick.addView(chip)
        }
        updatePreview()
    }

    private fun sendQuick(command: String) {
        if (command == "DB11") motorArmed = true
        send(command)
    }

    // ---------- 직접 입력 ----------

    private fun updatePreview() {
        val text = binding.etCommand.text.toString()
        if (text.isBlank()) {
            binding.tvPreview.text = ""
            return
        }
        val bytes = BoardProtocol.parseInput(text.trim(), binding.cbHex.isChecked)
        binding.tvPreview.text = if (bytes == null) getString(R.string.board_custom_invalid) else "TX ${BoardProtocol.toHex(bytes)}"
    }

    private fun sendCustom() {
        val text = binding.etCommand.text.toString().trim()
        val hex = binding.cbHex.isChecked
        val bytes = BoardProtocol.parseInput(text, hex)
        if (bytes == null) {
            appendLog(getString(R.string.board_custom_invalid))
            return
        }
        val board = connectedBoard ?: return
        // hex 로 직접 넣었어도 STX + 명령 두 글자로 시작하면 그 명령의 응답 모양으로 읽는다
        val kind = if (!hex) {
            BoardProtocol.replyKindOf(board, text)
        } else if (bytes.size >= 3 && (bytes[0].toInt() and 0xFF) == BoardProtocol.STX) {
            BoardProtocol.replyKindOf(board, String(bytes, 1, 2, Charsets.US_ASCII))
        } else {
            ReplyKind.RAW
        }
        if (!hex && text.startsWith("DB11")) motorArmed = true
        exchangeAndLog(bytes, kind, label = text)
    }

    private fun send(command: String) {
        val board = connectedBoard ?: return
        exchangeAndLog(BoardProtocol.frame(command), BoardProtocol.replyKindOf(board, command), label = command)
    }

    private fun exchangeAndLog(tx: ByteArray, kind: ReplyKind, label: String) {
        val current = link ?: return
        val board = connectedBoard ?: return
        lifecycleScope.launch {
            val result = withContext(serialDispatcher) { runCatching { current.exchange(tx, kind) } }
            result.onSuccess { ex ->
                appendLog("→ $label  [${BoardProtocol.toHex(ex.sent)}]")
                appendLog(describe(board, label, ex))
                ex.frame?.let { showStatus(board, label.take(2), it) }
            }.onFailure { e ->
                LogUtil.e("board exchange failed: ${e.localizedMessage}")
                appendLog(getString(R.string.board_io_error, e.localizedMessage ?: e.javaClass.simpleName))
            }
        }
    }

    /** 한 번 주고받은 결과를 기록 한 줄로 */
    private fun describe(board: Board, label: String, ex: BoardLink.Exchange): String {
        val sb = StringBuilder()
        if (ex.received.isEmpty()) {
            return if (ex.kind == ReplyKind.NONE) "← (응답 기다리지 않음)" else getString(R.string.board_no_reply, ex.elapsedMs)
        }
        sb.append("← [${BoardProtocol.toHex(ex.received)}] ${ex.elapsedMs}ms")
        val frame = ex.frame
        if (frame == null) {
            if (ex.kind != ReplyKind.RAW) sb.append("\n   ").append(getString(R.string.board_bad_frame))
            sb.append("\n   \"${BoardProtocol.toPrintable(ex.received)}\"")
            return sb.toString()
        }
        sb.append("\n   ").append(decode(board, label.take(2), frame))
        ex.extraFrames.forEach { sb.append("\n   + ").append(decode(board, label.take(2), it)) }
        return sb.toString()
    }

    private fun decode(board: Board, code: String, frame: BoardProtocol.Frame): String {
        if (frame.kind == ReplyKind.VERSION) {
            val v = BoardDecoder.version(frame) ?: return "VR ${BoardProtocol.toPrintable(frame.data)}"
            val kind = if (v.isDriveBoard) getString(R.string.board_drive) else getString(R.string.board_power)
            val mismatch = (board == Board.DRIVE) != v.isDriveBoard
            return "판 ${v.raw} → $kind ${v.date} rev ${v.revision}" + if (mismatch) "  ⚠ ${getString(R.string.board_type_mismatch)}" else ""
        }
        if (frame.kind == ReplyKind.ASCII && frame.flag != BoardProtocol.FLAG_OK) {
            return "FLAG ${BoardProtocol.flagName(frame.flag)}"
        }
        return when {
            board == Board.DRIVE && code == "BV" -> BoardDecoder.velocity(frame).let {
                if (!it.ok) getString(R.string.board_bv_fail) else "X ${it.xMm} mm  Y ${it.yMm} mm  θ ${(it.thetaDeci ?: 0) / 10.0}°  L ${it.leftMmPerSec}  R ${it.rightMmPerSec} mm/s"
            }
            board == Board.DRIVE && code == "AA" -> BoardDecoder.alarm(frame)?.let {
                "왼쪽 ${BoardDecoder.motorErrorText(it.leftError)} · 오른쪽 ${BoardDecoder.motorErrorText(it.rightError)} · 범퍼 ${BoardDecoder.bumperText(it.bumper)} · 비상정지 ${if (it.emg) "눌림" else "아님"}"
            } ?: "OK"
            board == Board.DRIVE && code == "AC" -> BoardDecoder.tenDigitFields(frame)?.joinToString("  ") ?: "OK"
            board == Board.POWER && (code == "PQ" || code == "PV") -> BoardDecoder.powerStatus(frame)?.let { powerText(it) } ?: "?"
            frame.kind == ReplyKind.LENGTH -> {
                val w = BoardDecoder.words(frame)
                "단어 ${w.size}개: " + w.take(40).joinToString(" ") + if (w.size > 40) " …" else ""
            }
            frame.data.isEmpty() -> "OK"
            else -> "OK \"${BoardProtocol.toPrintable(frame.data)}\""
        }
    }

    private fun powerText(s: BoardDecoder.PowerStatus): String {
        val sonar = s.sonarMm?.let { "  초음파(DL RL RR DR) ${it.joinToString(" ")} mm" } ?: ""
        return "배터리 ${s.batteryPercent}%  ${"%.1f".format(s.voltage)} V  ${"%.1f".format(s.current)} A  도킹 ${s.dockingStatus}  " +
            "입력 ${bits(s.inputs)}  출력 ${bits(s.outputs)}$sonar"
    }

    private fun bits(v: Int) = Integer.toBinaryString(v and 0xFF).padStart(8, '0')

    private fun showStatus(board: Board, code: String, frame: BoardProtocol.Frame) {
        if (frame.kind == ReplyKind.VERSION) return
        val text = when {
            board == Board.POWER && (code == "PQ" || code == "PV") -> BoardDecoder.powerStatus(frame)?.let { powerText(it) }
            board == Board.DRIVE && (code == "AA" || code == "AC" || code == "BV") -> decode(board, code, frame)
            else -> null
        } ?: return
        statusParts[code] = text
        binding.tvStatus.text = statusParts.values.joinToString("\n")
    }

    private val statusParts = LinkedHashMap<String, String>()

    // ---------- 주기 읽기 ----------

    private fun startPolling() {
        val current = link ?: return
        val board = connectedBoard ?: return
        pollJob?.cancel()
        statusParts.clear()
        val commands = if (board == Board.DRIVE) listOf("AA", "AC1") else listOf("PQ")
        pollJob = lifecycleScope.launch {
            var failures = 0
            while (isActive) {
                for (cmd in commands) {
                    // 구동 중에는 BV 응답으로 상태를 본다
                    if (motionJob?.isActive == true || shuttleJob?.isActive == true) continue
                    val r = withContext(serialDispatcher) {
                        runCatching { current.exchange(BoardProtocol.frame(cmd), BoardProtocol.replyKindOf(board, cmd)) }
                    }
                    val frame = r.getOrNull()?.frame
                    if (frame != null) {
                        failures = 0
                        showStatus(board, cmd.take(2), frame)
                    } else if (++failures == POLL_FAILURE_LIMIT) {
                        appendLog(getString(R.string.board_poll_no_reply, cmd))
                    }
                }
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    // ---------- 구동 시험 ----------

    @SuppressLint("ClickableViewAccessibility")
    private fun setupMotion() {
        binding.seekSpeed.progress = (DEFAULT_SPEED - MIN_SPEED) / SPEED_STEP
        updateSpeedLabel()
        binding.seekSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                speedMmPerSec = MIN_SPEED + progress * SPEED_STEP
                updateSpeedLabel()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
        })

        binding.btnArm.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(R.string.board_motion_arm)
                .setMessage(R.string.board_confirm_actuate)
                .setPositiveButton(R.string.board_send) { _, _ -> armMotor() }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        // 누르고 있는 동안만 움직인다 (좌, 우 바퀴 부호)
        holdToMove(binding.btnForward, 1, 1)
        holdToMove(binding.btnBackward, -1, -1)
        holdToMove(binding.btnLeft, -1, 1)
        holdToMove(binding.btnRight, 1, -1)

        binding.btnStop.setOnClickListener {
            stopShuttle(getString(R.string.board_shuttle_reason_user))
            stopMotion()
            val current = link ?: return@setOnClickListener
            lifecycleScope.launch {
                withContext(serialDispatcher) {
                    runCatching {
                        current.exchange(BoardProtocol.velocityCommand(0, 0), ReplyKind.VELOCITY)
                        current.exchange(BoardProtocol.frame("DB00"), ReplyKind.ASCII)
                    }
                }
                motorArmed = false
                appendLog(getString(R.string.board_motion_stopped))
            }
        }
    }

    private fun updateSpeedLabel() {
        binding.tvSpeed.text = getString(R.string.board_motion_speed, speedMmPerSec)
    }

    /** ROS 드라이버의 시작 순서: 오류 해제 → 속도 모드 → 서보 켜기 */
    private fun armMotor() {
        val current = link ?: return
        lifecycleScope.launch {
            for (cmd in listOf("CG", "CZ11", "DB11")) {
                val r = withContext(serialDispatcher) { runCatching { current.exchange(BoardProtocol.frame(cmd), ReplyKind.ASCII) } }
                val ex = r.getOrNull()
                appendLog("→ $cmd  " + when {
                    ex?.frame == null -> getString(R.string.board_no_reply, ex?.elapsedMs ?: 0)
                    ex.frame.isOk -> "OK"
                    else -> "FLAG ${BoardProtocol.flagName(ex.frame.flag)}"
                })
                if (cmd == "CG") delay(10)
            }
            motorArmed = true
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun holdToMove(button: View, leftSign: Int, rightSign: Int) {
        button.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    startMotion(leftSign, rightSign)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    stopMotion()
                }
            }
            true
        }
    }

    private fun startMotion(leftSign: Int, rightSign: Int) {
        val current = link ?: return
        if (connectedBoard != Board.DRIVE) return
        if (!motorArmed) appendLog(getString(R.string.board_motion_not_armed))
        motionJob?.cancel()
        motionJob = lifecycleScope.launch {
            var lastFail = false
            while (isActive) {
                val left = leftSign * speedMmPerSec
                val right = rightSign * speedMmPerSec
                val r = withContext(serialDispatcher) {
                    runCatching { current.exchange(BoardProtocol.velocityCommand(left, right), ReplyKind.VELOCITY) }
                }
                val frame = r.getOrNull()?.frame
                val fail = frame == null || !frame.isOk
                if (fail && !lastFail) {
                    appendLog(if (frame == null) getString(R.string.board_no_reply, r.getOrNull()?.elapsedMs ?: 0) else getString(R.string.board_bv_fail))
                }
                lastFail = fail
                if (frame != null) showStatus(Board.DRIVE, "BV", frame)
                delay(MOTION_INTERVAL_MS)
            }
        }
    }

    /** 움직임을 멈추고 0 속도를 여러 번 보낸다 */
    private fun stopMotion() {
        val job = motionJob ?: return
        job.cancel()
        motionJob = null
        val current = link ?: return
        CoroutineScope(serialDispatcher).launch {
            repeat(STOP_REPEAT) {
                runCatching { current.exchange(BoardProtocol.velocityCommand(0, 0), ReplyKind.VELOCITY) }
            }
        }
    }

    // ---------- 왕복 반복 시험 ----------

    private fun setupShuttle() {
        val prefs = getSharedPreferences(PREFS_SHUTTLE, MODE_PRIVATE)
        binding.etShuttleDistance.setText(prefs.getString(KEY_DISTANCE, "1"))
        binding.etShuttlePause.setText(prefs.getString(KEY_PAUSE, "60"))
        binding.etShuttleCycles.setText(prefs.getString(KEY_CYCLES, "0"))
        binding.btnShuttle.setOnClickListener {
            if (shuttleJob != null) stopShuttle(getString(R.string.board_shuttle_reason_user)) else confirmShuttle()
        }
    }

    private fun confirmShuttle() {
        val distance = binding.etShuttleDistance.text.toString()
        val pause = binding.etShuttlePause.text.toString()
        val cycles = binding.etShuttleCycles.text.toString()
        val config = ShuttlePlan.parse(distance, pause, cycles, speedMmPerSec)
        if (config == null) {
            appendLog(getString(R.string.board_shuttle_invalid))
            AlertDialog.Builder(this).setMessage(R.string.board_shuttle_invalid).setPositiveButton(android.R.string.ok, null).show()
            return
        }
        getSharedPreferences(PREFS_SHUTTLE, MODE_PRIVATE).edit()
            .putString(KEY_DISTANCE, distance.trim())
            .putString(KEY_PAUSE, pause.trim())
            .putString(KEY_CYCLES, cycles.trim())
            .apply()
        AlertDialog.Builder(this)
            .setTitle(R.string.board_section_shuttle)
            .setMessage(
                getString(
                    R.string.board_shuttle_confirm,
                    config.distanceMm / 1000.0, config.speedMmPerSec, (config.pauseMs / 1000).toInt(), timesText(config),
                )
            )
            .setPositiveButton(R.string.board_shuttle_start) { _, _ -> startShuttle(config) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun timesText(config: ShuttlePlan.Config) =
        if (config.infinite) getString(R.string.board_shuttle_infinite) else getString(R.string.board_shuttle_times, config.cycles)

    /** 밖에서 멈춘다. 정지·서보 끄기는 시험 코루틴의 finally 가 보낸다 */
    private fun stopShuttle(reason: String) {
        val job = shuttleJob ?: return
        if (shuttleCancelReason == null) shuttleCancelReason = reason
        job.cancel()
    }

    private fun startShuttle(config: ShuttlePlan.Config) {
        val current = link ?: return
        if (connectedBoard != Board.DRIVE || shuttleJob != null) return
        stopMotion()
        shuttleCancelReason = null
        val startedAt = SystemClock.elapsedRealtime()
        shuttleJob = lifecycleScope.launch {
            var done = 0
            var reason: String? = null
            try {
                appendLog(
                    getString(
                        R.string.board_shuttle_started,
                        config.distanceMm / 1000.0, config.speedMmPerSec, (config.pauseMs / 1000).toInt(), timesText(config),
                    )
                )
                // ROS 드라이버의 시작 순서: 오류 해제 → 속도 모드 → 서보 켜기. 실패하면 첫 BV 가 FAIL 로 답해 멈춘다
                for (cmd in listOf("CG", "CZ11", "DB11")) {
                    val ex = withContext(serialDispatcher) {
                        runCatching { current.exchange(BoardProtocol.frame(cmd), ReplyKind.ASCII) }.getOrNull()
                    }
                    appendLog("→ $cmd  " + when {
                        ex?.frame == null -> getString(R.string.board_no_reply, ex?.elapsedMs ?: 0)
                        ex.frame.isOk -> "OK"
                        else -> "FLAG ${BoardProtocol.flagName(ex.frame.flag)}"
                    })
                    if (cmd == "CG") delay(10)
                }
                motorArmed = true

                var cycle = 0
                while (config.infinite || cycle < config.cycles) {
                    cycle++
                    for (direction in intArrayOf(1, -1)) {
                        reason = runShuttleLeg(current, config, direction, cycle, startedAt)
                            ?: restShuttle(current, config, direction, cycle, startedAt)
                        if (reason != null) return@launch
                    }
                    done = cycle
                    appendLog(getString(R.string.board_shuttle_cycle_done, cycle, elapsedSince(startedAt)))
                }
                reason = getString(R.string.board_shuttle_reason_completed)
            } finally {
                val endReason = reason ?: shuttleCancelReason ?: getString(R.string.board_shuttle_reason_user)
                shuttleJob = null
                shuttleCancelReason = null
                // 연결이 그대로면 여기서 멈춘다. 끊겼으면 disconnect 가 정지·서보 끄기를 보낸다
                if (link === current) {
                    withContext(NonCancellable + serialDispatcher) {
                        runCatching {
                            repeat(STOP_REPEAT) { current.exchange(BoardProtocol.velocityCommand(0, 0), ReplyKind.VELOCITY) }
                            current.exchange(BoardProtocol.frame("DB00"), ReplyKind.ASCII)
                        }
                    }
                    motorArmed = false
                }
                if (!isDestroyed) {
                    val elapsed = elapsedSince(startedAt)
                    appendLog(getString(R.string.board_shuttle_end, endReason, done, elapsed))
                    binding.tvShuttleStatus.text = getString(R.string.board_shuttle_status_done, endReason, done, elapsed)
                    updateConnectionUi()
                }
            }
        }
        updateConnectionUi()
    }

    /**
     * 한 방향으로 정한 거리를 간다. 처음 BV 0 으로 시작 위치를 읽고, 오도메트리로 남은 거리를 재며 끝에서 속도를 줄인다.
     * @return 멈춰야 하는 까닭, 끝까지 갔으면 null
     */
    private suspend fun runShuttleLeg(
        current: BoardLink, config: ShuttlePlan.Config, direction: Int, cycle: Int, startedAt: Long,
    ): String? {
        val legName = legName(direction)
        val legStarted = SystemClock.elapsedRealtime()
        var start: Pair<Long, Long>? = null
        var travelled = 0.0
        var failures = 0
        while (true) {
            val remaining = config.distanceMm - travelled
            if (start != null && remaining <= ShuttlePlan.ARRIVE_TOLERANCE_MM) {
                val seconds = (SystemClock.elapsedRealtime() - legStarted) / 1000.0
                appendLog(getString(R.string.board_shuttle_leg_done, cycle, legName, travelled / 1000.0, seconds))
                return null
            }
            if (SystemClock.elapsedRealtime() - legStarted > config.legTimeoutMs) {
                return getString(R.string.board_shuttle_reason_timeout, legName, (config.legTimeoutMs / 1000).toInt())
            }
            val speed = if (start == null) 0 else direction * ShuttlePlan.commandSpeed(config, remaining)
            val reply = shuttleVelocity(current, speed)
            if (reply == null) {
                if (++failures >= SHUTTLE_FAILURE_LIMIT) return noReplyReason(current)
            } else {
                failures = 0
                ShuttlePlan.hazard(reply.bumper, reply.emg, direction)?.let { return hazardText(it) }
                val x = reply.xMm ?: return getString(R.string.board_shuttle_reason_no_odometry)
                val y = reply.yMm ?: return getString(R.string.board_shuttle_reason_no_odometry)
                val s = start
                if (s == null) start = x to y else travelled = ShuttlePlan.travelled(s.first, s.second, x, y)
            }
            binding.tvShuttleStatus.text = getString(
                R.string.board_shuttle_status_moving,
                cycleText(config, cycle), legName, travelled / 1000.0, config.distanceMm / 1000.0, elapsedSince(startedAt),
            )
            delay(MOTION_INTERVAL_MS)
        }
    }

    /** 멈춰 쉬는 동안에도 BV 0 을 보내 연결과 비상정지를 본다 (서보는 켜 둔다) */
    private suspend fun restShuttle(
        current: BoardLink, config: ShuttlePlan.Config, afterDirection: Int, cycle: Int, startedAt: Long,
    ): String? {
        val end = SystemClock.elapsedRealtime() + config.pauseMs
        var failures = 0
        while (true) {
            val left = end - SystemClock.elapsedRealtime()
            if (left <= 0) return null
            val reply = shuttleVelocity(current, 0)
            if (reply == null) {
                if (++failures >= SHUTTLE_FAILURE_LIMIT) return noReplyReason(current)
            } else {
                failures = 0
                ShuttlePlan.hazard(reply.bumper, reply.emg, 0)?.let { return hazardText(it) }
            }
            binding.tvShuttleStatus.text = getString(
                R.string.board_shuttle_status_pausing,
                cycleText(config, cycle), legName(afterDirection), ceil(left / 1000.0).toInt(), elapsedSince(startedAt),
            )
            delay(min(SHUTTLE_REST_INTERVAL_MS, left))
        }
    }

    /** 좌우 같은 속도로 BV 를 한 번 보낸다. OK 응답이 아니면 null */
    private suspend fun shuttleVelocity(current: BoardLink, mmPerSec: Int): BoardDecoder.VelocityReply? {
        val result = withContext(serialDispatcher) {
            runCatching { current.exchange(BoardProtocol.velocityCommand(mmPerSec, mmPerSec), ReplyKind.VELOCITY) }
        }
        val frame = result.getOrNull()?.frame ?: return null
        showStatus(Board.DRIVE, "BV", frame)
        return BoardDecoder.velocity(frame).takeIf { it.ok }
    }

    /** BV 가 계속 실패하면 AA 로 까닭(비상정지·모터 오류 등)을 물어 덧붙인다 */
    private suspend fun noReplyReason(current: BoardLink): String {
        val base = getString(R.string.board_shuttle_reason_no_reply)
        val frame = withContext(serialDispatcher) {
            runCatching { current.exchange(BoardProtocol.frame("AA"), ReplyKind.ASCII) }.getOrNull()?.frame
        } ?: return base
        return "$base · AA: ${decode(Board.DRIVE, "AA", frame)}"
    }

    private fun hazardText(hazard: ShuttlePlan.Hazard) = getString(
        when (hazard) {
            ShuttlePlan.Hazard.EMERGENCY -> R.string.board_shuttle_reason_emergency
            ShuttlePlan.Hazard.SERVO_SWITCH_OFF -> R.string.board_shuttle_reason_servo_switch
            ShuttlePlan.Hazard.FRONT_BUMPER -> R.string.board_shuttle_reason_front_bumper
            ShuttlePlan.Hazard.BACK_BUMPER -> R.string.board_shuttle_reason_back_bumper
        }
    )

    private fun legName(direction: Int) =
        getString(if (direction > 0) R.string.board_shuttle_forward else R.string.board_shuttle_backward)

    private fun cycleText(config: ShuttlePlan.Config, cycle: Int) =
        if (config.infinite) "$cycle" else "$cycle/${config.cycles}"

    private fun elapsedSince(startedAt: Long) = ShuttlePlan.formatElapsed(SystemClock.elapsedRealtime() - startedAt)

    // ---------- 기록 ----------

    private fun appendLog(line: String) {
        logLines.addFirst("${timeFormat.format(Date())}  $line")
        while (logLines.size > MAX_LOG_LINES) logLines.removeLast()
        binding.tvLog.text = logLines.joinToString("\n")
    }

    companion object {
        private const val ACTION_USB_PERMISSION = "com.hyulimrobot.tetra.USB_PERMISSION"

        private const val POLL_INTERVAL_MS = 300L
        private const val POLL_FAILURE_LIMIT = 3
        /** ROS 드라이버는 cmd_vel 이 0.5 초 끊기면 멈춘다. 그보다 충분히 자주 보낸다 */
        private const val MOTION_INTERVAL_MS = 100L
        private const val STOP_REPEAT = 3
        /** 반복 시험: 쉬는 동안 BV 0 을 보내 연결·비상정지를 보는 간격 */
        private const val SHUTTLE_REST_INTERVAL_MS = 200L
        /** 반복 시험: BV 가 이만큼 잇달아 실패하면 멈춘다 */
        private const val SHUTTLE_FAILURE_LIMIT = 10

        private const val PREFS_SHUTTLE = "board_shuttle"
        private const val KEY_DISTANCE = "distance_m"
        private const val KEY_PAUSE = "pause_sec"
        private const val KEY_CYCLES = "cycles"

        private const val MIN_SPEED = 50
        private const val SPEED_STEP = 10
        private const val DEFAULT_SPEED = 100

        private const val MAX_LOG_LINES = 300

        fun start(context: Context) {
            context.startActivity(Intent(context, BoardTestActivity::class.java))
        }
    }
}
