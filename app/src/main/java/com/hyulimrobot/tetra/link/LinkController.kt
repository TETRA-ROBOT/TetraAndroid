package com.hyulimrobot.tetra.link

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.hyulimrobot.tetra.LogUtil
import com.hyulimrobot.tetra.RecentIpList
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import kotlin.concurrent.thread

/**
 * 로봇과 잇는 줄을 고르고(USB > 블루투스) 끊기면 다시 잇는다. 앱에 하나이고 모든 함수는 화면 스레드에서 부른다.
 *
 * 웹 화면 주소가 늘 127.0.0.1 이라, 새 줄이 이어지면 로봇이 같은지 확인할 때까지 중계 서버를 닫아 둔다.
 * 다른 로봇이면 [State.epoch] 가 늘고, 화면이 앞 로봇의 페이지를 치운 뒤 [onPageCleared] 를 불러야 열린다.
 */
@SuppressLint("StaticFieldLeak") // applicationContext 만 쥔다
object LinkController {
    val SERVICE_UUID: UUID = UUID.fromString("7e7a0b5c-5d1e-4c57-9a5e-2f1d6c0a7e01")
    private const val ACCESSORY_MANUFACTURER = "TETRA"
    private const val ACCESSORY_MODEL = "TETRA Web Console"
    private const val ACTION_USB_PERMISSION = "com.hyulimrobot.tetra.USB_ACCESSORY_PERMISSION"

    private const val POLL_MS = 2_000L
    private const val USB_REOPEN_MS = 1_000L
    private const val PROBE_RETRY_MS = 2_000L
    private const val BT_SYNC_TIMEOUT_MS = 15_000L
    private const val BT_FAILS_BEFORE_HINT = 3
    private val BT_BACKOFF_MS = longArrayOf(1_000, 2_000, 5_000)
    /** 화면을 떠난 채 끊겨 있으면 이만큼만 더 찾고 멈춘다 (화면으로 돌아오면 다시 찾는다) */
    private const val BACKGROUND_GRACE_MS = 120_000L

    enum class Kind { USB, BLUETOOTH }

    enum class Phase {
        /** 이을 로봇이 없다 (한 번도 이은 적 없음) */
        IDLE,
        PERMISSION,
        SEARCHING,
        SYNCING,
        /** 줄은 이어졌지만 웹 관제가 답하지 않는다 */
        WAITING_WEB,
        CONNECTED,
        /** 이어져 있다가 끊겼다 */
        LOST,
        VERSION_MISMATCH,
    }

    enum class Hint { NONE, USB_PERMISSION, BT_PERMISSION, BT_OFF, PLUG_CABLE, NOT_PAIRED, MAYBE_UNREGISTERED, RELAY_FAILED }

    data class State(
        val phase: Phase = Phase.IDLE,
        val kind: Kind? = null,
        val robotName: String? = null,
        val hint: Hint = Hint.NONE,
        /** 웹 화면을 처음부터 다시 열어야 할 때마다 는다 */
        val epoch: Int = 0,
        val port: Int = 0,
    ) {
        val origin: String? get() = if (port == 0) null else "http://127.0.0.1:$port"
    }

    var state = State()
        private set
    var listener: ((State) -> Unit)? = null
        set(value) {
            field = value
            value?.invoke(state)
        }

    private lateinit var context: Context
    private lateinit var usbManager: UsbManager
    private val main = Handler(Looper.getMainLooper())
    private val relay = LocalRelay()
    val robots: LinkRobotStore by lazy { LinkRobotStore(context) }

    /** 사용자가 와이파이 주소로 접속했거나 앱을 끝냈으면 false */
    var active = false
        private set
    private var started = false
    private var visibleScreens = 0
    private val visible get() = visibleScreens > 0
    private var hiddenAt = 0L

    private var session: TunnelSession? = null
    private var kind: Kind? = null
    private var btRobot: LinkRobot? = null
    private var sessionReachedReady = false
    private var hadConnection = false

    private var usbOpening = false
    private var usbPermissionAsked = false
    private var usbDenied = false

    private var btConnecting = false
    private var btAttempt = 0
    private var btSocket: BluetoothSocket? = null
    private var btFailures = 0
    private var btPaused = false

    private var identity: RobotIdentity? = null
    /** [identity] 가 지금 세션의 로봇으로 확인됐는지 */
    private var verified = false
    private var probing = false
    private var epoch = 0
    private var clearedEpoch = 0

    // ---------- 화면이 부르는 것 ----------

    fun start(appContext: Context) {
        if (started) return
        started = true
        context = appContext.applicationContext
        usbManager = context.getSystemService(UsbManager::class.java)
        ContextCompat.registerReceiver(context, receiver, IntentFilter(ACTION_USB_PERMISSION), ContextCompat.RECEIVER_NOT_EXPORTED)
        // 블루투스 방송은 시스템과 다른 UID 가 보내 NOT_EXPORTED 로는 못 받는다. 둘 다 시스템만 보낼 수 있는 방송이라 열어도 된다
        val system = IntentFilter(UsbManager.ACTION_USB_ACCESSORY_DETACHED).apply { addAction(BluetoothAdapter.ACTION_STATE_CHANGED) }
        ContextCompat.registerReceiver(context, receiver, system, ContextCompat.RECEIVER_EXPORTED)
    }

    /** USB·블루투스를 쓴다 (앱을 켤 때, 케이블을 꽂을 때, 등록한 로봇을 고를 때) */
    fun activate() {
        active = true
        usbDenied = false
        usbPermissionAsked = false
        seek()
    }

    /** 등록한 로봇으로 바꾼다. USB 로 이어져 있으면 뽑은 뒤에 쓴다 */
    fun useRobot(robot: LinkRobot) {
        robots.use(robot)
        btFailures = 0
        if (kind == Kind.BLUETOOTH && btRobot?.address != robot.address) dropSession(graceful = true)
        cancelBluetoothConnect()
        activate()
    }

    /** 등록을 지운다. 지금 붙어 있으면 끊는다 */
    fun forgetRobot(address: String) {
        robots.remove(address)
        cancelBluetoothConnect()
        if (kind == Kind.BLUETOOTH && btRobot?.address == address) dropSession(graceful = true)
        btFailures = 0
        if (session == null) publishDisconnected()
        if (active) seek()
    }

    /** 와이파이 주소로 접속하거나 앱을 끝낼 때. 다시 [activate] 할 때까지 아무것도 잇지 않는다 */
    fun deactivate() {
        active = false
        main.removeCallbacks(seekLater)
        dropSession(graceful = true)
        cancelBluetoothConnect()
        hadConnection = false
        publish(Phase.IDLE)
        LinkService.setRunning(context, false)
    }

    /** 화면마다 onStart·onStop 에서 부른다. 다음 화면의 onStart 가 앞 화면의 onStop 보다 먼저라 개수로 센다 */
    fun setVisible(value: Boolean) {
        visibleScreens = (visibleScreens + if (value) 1 else -1).coerceAtLeast(0)
        if (value) {
            if (active) seek()
        } else if (!visible) {
            hiddenAt = SystemClock.elapsedRealtime()
        }
    }

    /** 로봇 등록 화면이 주변을 찾는 동안에는 자동 접속을 멈춘다 (검색과 접속이 서로 방해한다) */
    fun pauseBluetooth(paused: Boolean) {
        btPaused = paused
        if (paused) cancelBluetoothConnect() else if (active) seek()
    }

    /** 화면이 앞 로봇의 페이지를 치웠다 */
    fun onPageCleared(clearedEpoch: Int) {
        this.clearedEpoch = clearedEpoch
        openGateIfReady()
    }

    fun requestUsbPermission() {
        usbPermissionAsked = false
        usbDenied = false
        seek()
    }

    fun hasAccessory(): Boolean = started && findAccessory() != null

    fun hasBluetoothPermission(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun adapter(ctx: Context): BluetoothAdapter? = ctx.getSystemService(BluetoothManager::class.java)?.adapter

    // ---------- 고르기 ----------

    private val seekLater = Runnable { seek() }

    private fun seekIn(delayMs: Long) {
        main.removeCallbacks(seekLater)
        main.postDelayed(seekLater, delayMs)
    }

    /** 지금 할 수 있는 가장 좋은 줄을 잇는다. 이을 것이 남아 있으면 잠시 뒤 다시 본다 */
    private fun seek() {
        main.removeCallbacks(seekLater)
        if (!active) return
        if (session == null && !visible && SystemClock.elapsedRealtime() - hiddenAt > BACKGROUND_GRACE_MS) {
            cancelBluetoothConnect()
            LinkService.setRunning(context, false)
            return
        }
        if (session != null && visible) LinkService.setRunning(context, true)
        if (kind == Kind.USB || usbOpening) return
        if (seekUsb()) return
        if (session == null) seekBluetooth()
        // 케이블은 방송 없이 나타날 수 있다 (로봇 프로그램 재시작, 다른 앱이 쥐고 있다가 놓음)
        seekIn(POLL_MS)
    }

    private fun findAccessory(): UsbAccessory? =
        usbManager.accessoryList?.firstOrNull { it.manufacturer == ACCESSORY_MANUFACTURER && it.model == ACCESSORY_MODEL }

    /** @return USB 를 잇는 중이거나 허용을 기다리면 true */
    private fun seekUsb(): Boolean {
        val accessory = findAccessory()
        if (accessory == null) {
            usbDenied = false
            usbPermissionAsked = false
            return false
        }
        if (usbManager.hasPermission(accessory)) {
            openUsb(accessory)
            return true
        }
        if (usbDenied) {
            // 거절했으면 블루투스로 쓸 수 있을 때는 그쪽을 쓴다
            if (robots.last() != null) return false
            publish(Phase.PERMISSION, Hint.USB_PERMISSION)
            return true
        }
        if (!usbPermissionAsked && visible) {
            usbPermissionAsked = true
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
            usbManager.requestPermission(accessory, PendingIntent.getBroadcast(context, 0, intent, flags))
        }
        if (session == null) publish(Phase.PERMISSION, Hint.USB_PERMISSION)
        return session == null
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    usbDenied = !intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    seek()
                }
                UsbManager.ACTION_USB_ACCESSORY_DETACHED -> {
                    usbDenied = false
                    usbPermissionAsked = false
                    // 닫힘은 onSessionChanged 로 온다
                    if (kind == Kind.USB) session?.close() else seek()
                }
                BluetoothAdapter.ACTION_STATE_CHANGED -> if (kind != Kind.USB) {
                    btFailures = 0
                    cancelBluetoothConnect()
                    seek()
                }
            }
        }
    }

    // ---------- USB ----------

    private fun openUsb(accessory: UsbAccessory) {
        usbOpening = true
        if (session == null) publish(Phase.SEARCHING)
        thread(isDaemon = true, name = "link-usb-open") {
            val pfd = try {
                usbManager.openAccessory(accessory)
            } catch (e: Exception) {
                LogUtil.w("openAccessory failed: $e")
                null
            }
            main.post {
                usbOpening = false
                if (pfd == null) {
                    if (session == null) publishDisconnected()
                    if (active) seekIn(USB_REOPEN_MS)
                    return@post
                }
                if (!active) {
                    thread(isDaemon = true) { runCatching { pfd.close() } }
                    return@post
                }
                val input = FileInputStream(pfd.fileDescriptor)
                val output = FileOutputStream(pfd.fileDescriptor)
                cancelBluetoothConnect()
                attach(Kind.USB, null, StreamTransport.usb(input, output) { pfd.close() })
            }
        }
    }

    // ---------- 블루투스 ----------

    @SuppressLint("MissingPermission")
    private fun seekBluetooth() {
        if (btConnecting || btPaused) return
        val robot = robots.last()
        if (robot == null) {
            publishDisconnected()
            return
        }
        if (!hasBluetoothPermission(context)) return publish(Phase.PERMISSION, Hint.BT_PERMISSION)
        val adapter = adapter(context)
        if (adapter == null || !adapter.isEnabled) return publish(Phase.PERMISSION, Hint.BT_OFF)
        val device = try {
            adapter.getRemoteDevice(robot.address)
        } catch (e: IllegalArgumentException) {
            LogUtil.e("bad robot address: $e")
            return
        }
        // 짝짓기가 없는데 접속하면 안드로이드가 짝짓기 창을 갑자기 띄운다
        if (device.bondState != BluetoothDevice.BOND_BONDED) return publishDisconnected(Hint.NOT_PAIRED)

        btConnecting = true
        val attempt = ++btAttempt
        btRobot = robot
        publishDisconnected(if (btFailures >= BT_FAILS_BEFORE_HINT) Hint.MAYBE_UNREGISTERED else Hint.NONE)
        if (visible) LinkService.setRunning(context, true)
        thread(isDaemon = true, name = "link-bt-connect") {
            var socket: BluetoothSocket? = null
            val transport = try {
                runCatching { adapter.cancelDiscovery() }
                val s = device.createRfcommSocketToServiceRecord(SERVICE_UUID)
                socket = s
                main.post { if (attempt == btAttempt) btSocket = s else closeQuietly(s) }
                s.connect()
                StreamTransport.bluetooth(s.inputStream, s.outputStream) { s.close() }
            } catch (e: Exception) {
                LogUtil.w("bluetooth connect failed: $e")
                closeQuietly(socket)
                null
            }
            main.post {
                if (attempt != btAttempt) {
                    if (transport != null) closeQuietly(socket)
                    return@post
                }
                btConnecting = false
                btSocket = null
                if (transport == null) onBluetoothFailed() else attach(Kind.BLUETOOTH, robot, transport)
            }
        }
    }

    private fun onBluetoothFailed() {
        btFailures++
        publishDisconnected(if (btFailures >= BT_FAILS_BEFORE_HINT) Hint.MAYBE_UNREGISTERED else Hint.NONE)
        if (active) seekIn(BT_BACKOFF_MS[(btFailures - 1).coerceIn(0, BT_BACKOFF_MS.size - 1)])
    }

    private fun cancelBluetoothConnect() {
        btAttempt++
        btConnecting = false
        btSocket?.let { closeQuietly(it) }
        btSocket = null
    }

    private fun closeQuietly(socket: BluetoothSocket?) {
        if (socket != null) thread(isDaemon = true) { runCatching { socket.close() } }
    }

    // ---------- 세션 ----------

    private fun attach(newKind: Kind, robot: LinkRobot?, transport: Transport) {
        // 블루투스로 쓰다가 케이블을 꽂으면 옮긴다. 중계 포트는 그대로다
        dropSession(graceful = true)
        val port = try {
            relay.start()
        } catch (e: Exception) {
            LogUtil.e("relay start failed: $e")
            thread(isDaemon = true) { transport.close() }
            publishDisconnected(Hint.RELAY_FAILED)
            seekIn(POLL_MS)
            return
        }
        LogUtil.d("link attached: $newKind, relay port $port")
        kind = newKind
        btRobot = robot
        sessionReachedReady = false
        verified = false
        val s = TunnelSession(transport) { changed -> main.post { onSessionChanged(changed) } }
        session = s
        if (visible) LinkService.setRunning(context, true)
        publish(Phase.SYNCING)
        s.start()
        if (newKind == Kind.BLUETOOTH) watchBluetoothSync(s)
    }

    /** 블루투스는 붙었는데 로봇 프로그램이 답하지 않으면 끊고 다시 붙는다 */
    private fun watchBluetoothSync(s: TunnelSession) {
        main.postDelayed({
            if (session === s && s.state == TunnelSession.State.SYNCING) s.close()
        }, BT_SYNC_TIMEOUT_MS)
    }

    private fun dropSession(graceful: Boolean) {
        val s = session ?: return
        relay.gate = null
        session = null
        kind = null
        if (graceful) s.shutdown() else s.close()
    }

    private fun onSessionChanged(s: TunnelSession) {
        if (s !== session) return
        when (s.state) {
            TunnelSession.State.SYNCING -> {
                relay.gate = null
                publish(if (sessionReachedReady) Phase.LOST else Phase.SYNCING)
                if (sessionReachedReady && kind == Kind.BLUETOOTH) watchBluetoothSync(s)
            }
            TunnelSession.State.READY -> {
                sessionReachedReady = true
                hadConnection = true
                btFailures = 0
                val address = btRobot?.address
                if (!verified && address != null && identity?.bluetoothAddress == address) verified = true
                if (verified) onVerified() else probe(s)
            }
            TunnelSession.State.STALLED -> {
                relay.gate = null
                publish(Phase.LOST)
            }
            TunnelSession.State.VERSION_MISMATCH -> {
                relay.gate = null
                publish(Phase.VERSION_MISMATCH)
            }
            TunnelSession.State.CLOSED -> {
                val was = kind
                relay.gate = null
                session = null
                kind = null
                LogUtil.d("link closed: $was")
                if (was == Kind.BLUETOOTH && !sessionReachedReady) {
                    onBluetoothFailed()
                } else {
                    publishDisconnected()
                    seekIn(if (was == Kind.USB && findAccessory() != null) USB_REOPEN_MS else if (was == Kind.USB) 0 else BT_BACKOFF_MS[0])
                }
            }
        }
    }

    /** 이어진 로봇이 앞서 보던 로봇인지 GET /info 로 확인한다. 웹 관제가 꺼져 있으면 켜질 때까지 되풀이한다 */
    private fun probe(s: TunnelSession) {
        if (probing) return
        probing = true
        if (state.phase != Phase.WAITING_WEB) publish(Phase.SYNCING)
        thread(isDaemon = true, name = "link-probe") {
            val body = InfoProbe.fetch(s)
            main.post {
                probing = false
                val now = session ?: return@post
                if (now !== s) {
                    // 확인하는 사이 줄이 바뀌었다
                    if (now.state == TunnelSession.State.READY && !verified) probe(now)
                    return@post
                }
                if (s.state != TunnelSession.State.READY) return@post
                if (body == null) {
                    publish(Phase.WAITING_WEB)
                    main.postDelayed({
                        if (session === s && !verified && s.state == TunnelSession.State.READY) probe(s)
                    }, PROBE_RETRY_MS)
                    return@post
                }
                val found = RobotIdentity.parse(body).copy(bluetoothAddress = btRobot?.address)
                val before = identity
                if (before != null && before.isSameRobot(found)) {
                    identity = found.copy(bluetoothAddress = found.bluetoothAddress ?: before.bluetoothAddress)
                } else {
                    identity = found
                    epoch++
                }
                verified = true
                onVerified()
            }
        }
    }

    private fun onVerified() {
        openGateIfReady()
        publish(Phase.CONNECTED)
    }

    private fun openGateIfReady() {
        val s = session ?: return
        if (verified && s.state == TunnelSession.State.READY && clearedEpoch == epoch) relay.gate = s
    }

    // ---------- 상태 ----------

    private fun publishDisconnected(hint: Hint = Hint.NONE) {
        val hasRobot = robots.last() != null
        val phase = when {
            hadConnection -> Phase.LOST
            hasRobot || usbOpening -> Phase.SEARCHING
            else -> Phase.IDLE
        }
        publish(phase, if (hint == Hint.NONE && !hasRobot) Hint.PLUG_CABLE else hint)
        if (!hasRobot && !usbOpening) LinkService.setRunning(context, false)
    }

    private fun publish(phase: Phase, hint: Hint = Hint.NONE) {
        val next = State(phase, kind, robotName(), hint, epoch, relay.port)
        if (next == state) return
        state = next
        listener?.invoke(next)
    }

    private fun robotName(): String? {
        if (kind == null) return robots.last()?.name
        btRobot?.let { return it.name }
        if (!verified) return null
        val id = identity ?: return null
        // USB 로 이어진 로봇이 등록한 로봇이면 그 이름을 쓴다
        robots.load().firstOrNull { it.address == id.bluetoothAddress }?.let { return it.name }
        val base = id.namespace.trim('/').ifBlank { RecentIpList.modelDisplayName(id.model) ?: "TETRA" }
        return id.ips.minOrNull()?.let { "$base ($it)" } ?: base
    }
}
