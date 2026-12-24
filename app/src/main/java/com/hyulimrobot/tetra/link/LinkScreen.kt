package com.hyulimrobot.tetra.link

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import com.hyulimrobot.tetra.R
import com.hyulimrobot.tetra.WebDownloadHelper
import com.hyulimrobot.tetra.databinding.ActivityMainBinding
import com.hyulimrobot.tetra.link.LinkController.Hint
import com.hyulimrobot.tetra.link.LinkController.Kind
import com.hyulimrobot.tetra.link.LinkController.Phase

/**
 * USB·블루투스로 연 웹 화면: 상태 한 줄, 끊김 덮개, 첫 화면 열기와 다시 시도.
 * 이미 열린 화면은 끊겼다 이어져도 새로고침하지 않는다 (웹이 스스로 다시 연결한다). 로봇이 바뀌었을 때만 처음부터 연다.
 */
class LinkScreen(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val host: Host,
) {
    interface Host {
        /** 앞 로봇에서 연 새 창과 저장하던 파일을 치운다 */
        fun onLinkPageDiscarded()
        /** 파일 저장을 허용할 주소가 바뀌었다 */
        fun onLinkOrigin(origin: String)
        fun showWifiScreen()
    }

    private val main = Handler(Looper.getMainLooper())
    private var state = LinkController.State()

    /** 웹뷰가 USB·블루투스 화면을 보이는 중 (와이파이 화면이면 false) */
    var isShowing = false
        private set

    /** 웹뷰에 든 페이지가 속한 epoch. 아직 없으면 -1 */
    private var pageEpoch = NO_PAGE
    private var pageOk = false
    private var loading = false
    private var loadFailed = false
    private var clearHistory = false

    /** 앞 로봇의 페이지를 치우는 중. 나가기 확인 창을 띄우지 않는다 */
    var isBlanking = false
        private set

    private val bluetoothPermission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) LinkController.activate() else openAppSettings()
    }
    private val enableBluetooth = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { }

    init {
        binding.btnLink.setOnClickListener { RobotRegisterActivity.start(activity) }
        binding.btnLinkRobots.setOnClickListener { RobotRegisterActivity.start(activity) }
        binding.linkStatusBar.setOnClickListener { RobotRegisterActivity.start(activity) }
        binding.btnLinkWifi.setOnClickListener { host.showWifiScreen() }
        binding.btnLinkAction.setOnClickListener { onAction() }
    }

    fun attach() {
        LinkController.listener = ::render
    }

    fun detach() {
        LinkController.listener = null
        main.removeCallbacksAndMessages(null)
    }

    /** 이 화면이 여는 주소. USB·블루투스 화면이 아니면 null */
    val origin: String? get() = if (isShowing) state.origin else null

    /** 와이파이 화면으로 간다. 웹뷰에는 곧 다른 주소가 열린다 */
    fun leave() {
        LinkController.deactivate()
        isShowing = false
        pageEpoch = NO_PAGE
        pageOk = false
        loading = false
        isBlanking = false
        main.removeCallbacksAndMessages(null)
        render(LinkController.state)
        binding.linkStatusBar.isVisible = false
    }

    /** 웹뷰가 앞 로봇의 페이지를 들고 있는 채로 첫 화면(IP 입력)으로 간다 */
    fun leaveToWifiScreen() {
        leave()
        binding.xmlWebView.loadUrl(BLANK)
        binding.linkStatusBar.isVisible = true
    }

    private fun render(next: LinkController.State) {
        state = next
        val show = LinkController.active && next.phase != Phase.IDLE
        if (show && !isShowing) {
            isShowing = true
            pageEpoch = NO_PAGE
            pageOk = false
            loading = false
            binding.ipSection.isVisible = false
        } else if (!show && isShowing) {
            isShowing = false
            binding.ipSection.isVisible = true
        }
        if (isShowing || binding.ipSection.isVisible) binding.linkStatusBar.isVisible = true

        if (isShowing) {
            if (next.phase == Phase.CONNECTED) {
                when {
                    pageEpoch != next.epoch -> beginNewPage(next)
                    !pageOk && !loading && !isBlanking -> loadRoot()
                }
            } else if (!pageOk) {
                // 첫 화면을 받다가 끊겼다: 일부만 받은 화면을 쓰지 않고 이어진 뒤 처음부터 다시 연다
                loading = false
            }
        }
        renderViews()
    }

    // ---------- 페이지 ----------

    /** 주소가 모두 127.0.0.1 이라, 앞 로봇의 페이지가 완전히 사라진 뒤에만 새 로봇으로 길을 연다 */
    private fun beginNewPage(s: LinkController.State) {
        pageEpoch = s.epoch
        pageOk = false
        loading = false
        host.onLinkPageDiscarded()
        s.origin?.let { host.onLinkOrigin(it) }
        if (binding.xmlWebView.url == null) {
            onBlank()
        } else {
            isBlanking = true
            binding.xmlWebView.stopLoading()
            binding.xmlWebView.loadUrl(BLANK)
        }
    }

    private fun onBlank() {
        isBlanking = false
        clearHistory = true
        LinkController.onPageCleared(pageEpoch)
        if (state.phase == Phase.CONNECTED && pageEpoch == state.epoch) loadRoot()
        renderViews()
    }

    private fun loadRoot() {
        main.removeCallbacks(retryLoad)
        val origin = state.origin ?: return
        loading = true
        loadFailed = false
        binding.xmlWebView.loadUrl("$origin/")
    }

    private val retryLoad = Runnable {
        if (isShowing && !pageOk && !loading && !isBlanking && state.phase == Phase.CONNECTED && pageEpoch == state.epoch) {
            loadRoot()
            renderViews()
        }
    }

    fun onPageStarted(url: String?) {
        if (isShowing && url != BLANK) loadFailed = false
    }

    /** 첫 화면을 못 열었다 (로봇 프로그램이 재시작 중이면 접속이 RESET 된다) */
    fun onMainFrameError(url: String) {
        if (!isShowing || url == BLANK || isBlanking) return
        pageOk = false
        loading = false
        loadFailed = true
        main.removeCallbacks(retryLoad)
        main.postDelayed(retryLoad, RETRY_MS)
        renderViews()
    }

    fun onPageFinished(url: String?) {
        if (!isShowing) return
        if (isBlanking) {
            if (url == BLANK) onBlank()
            return
        }
        if (url == null || url == BLANK || loadFailed || state.phase != Phase.CONNECTED || pageEpoch != state.epoch) return
        if (WebDownloadHelper.originOf(url) != state.origin) return
        pageOk = true
        loading = false
        if (clearHistory) {
            clearHistory = false
            binding.xmlWebView.clearHistory()
        }
        renderViews()
    }

    fun onProgress(percent: Int) {
        if (!isShowing) return
        binding.linkPageProgress.progress = percent
        binding.linkPageProgress.isVisible = !isBlanking && percent in 1..99
    }

    // ---------- 보이기 ----------

    private fun renderViews() {
        val s = state
        val waitingWeb = s.phase == Phase.WAITING_WEB || (s.phase == Phase.CONNECTED && loadFailed && !pageOk)
        val covered = isShowing && !(s.phase == Phase.CONNECTED && pageOk)

        val label = activity.getString(
            when {
                waitingWeb -> R.string.link_status_waiting
                s.phase == Phase.IDLE -> R.string.link_status_idle
                s.phase == Phase.PERMISSION -> R.string.link_status_permission
                s.phase == Phase.SEARCHING -> R.string.link_status_searching
                s.phase == Phase.SYNCING -> R.string.link_status_syncing
                s.phase == Phase.CONNECTED -> R.string.link_status_connected
                s.phase == Phase.VERSION_MISMATCH -> R.string.link_status_version
                else -> R.string.link_status_lost
            }
        )
        val kind = when (s.kind) {
            Kind.USB -> activity.getString(R.string.link_kind_usb)
            Kind.BLUETOOTH -> activity.getString(R.string.link_kind_bluetooth)
            null -> null
        }
        binding.tvLinkStatus.text =
            if (s.phase == Phase.IDLE) label else listOfNotNull(label, kind, s.robotName).joinToString(" · ")
        binding.linkStatusDot.background.mutate().setTint(
            activity.getColor(
                when {
                    s.phase == Phase.IDLE -> R.color.on_surface
                    s.phase == Phase.LOST || s.phase == Phase.VERSION_MISMATCH -> R.color.emergency_stop
                    s.phase == Phase.CONNECTED && !waitingWeb -> R.color.link_ok
                    else -> R.color.link_busy
                }
            )
        )
        if (!isShowing) binding.linkPageProgress.isVisible = false

        if (covered && !binding.linkOverlay.isVisible) coverWeb()
        binding.linkOverlay.isVisible = covered
        if (covered) renderOverlay(s, waitingWeb)

        val keepOn = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (isShowing) activity.window.addFlags(keepOn) else activity.window.clearFlags(keepOn)
    }

    private fun renderOverlay(s: LinkController.State, waitingWeb: Boolean) {
        val title = when {
            waitingWeb -> R.string.link_title_waiting
            s.phase == Phase.CONNECTED -> R.string.link_title_loading
            s.phase == Phase.VERSION_MISMATCH -> R.string.link_status_version
            s.phase == Phase.PERMISSION -> R.string.link_status_permission
            s.hint == Hint.PLUG_CABLE -> R.string.link_title_cable
            s.phase == Phase.LOST -> R.string.link_title_lost
            s.phase == Phase.SYNCING -> R.string.link_status_syncing
            else -> R.string.link_status_searching
        }
        val message = when {
            waitingWeb -> R.string.link_msg_waiting
            s.phase == Phase.VERSION_MISMATCH -> R.string.link_msg_version
            s.phase == Phase.CONNECTED -> if (s.kind == Kind.BLUETOOTH) R.string.link_msg_loading_bt else R.string.link_msg_syncing
            else -> when (s.hint) {
                Hint.USB_PERMISSION -> R.string.link_msg_usb_permission
                Hint.BT_PERMISSION -> R.string.link_msg_bt_permission
                Hint.BT_OFF -> R.string.link_msg_bt_off
                Hint.PLUG_CABLE -> R.string.link_msg_cable
                Hint.NOT_PAIRED -> R.string.link_msg_not_paired
                Hint.MAYBE_UNREGISTERED -> R.string.link_msg_unregistered
                Hint.RELAY_FAILED -> R.string.link_msg_relay
                Hint.NONE -> when (s.phase) {
                    Phase.LOST -> R.string.link_msg_lost
                    Phase.SYNCING -> R.string.link_msg_syncing
                    else -> R.string.link_msg_searching
                }
            }
        }
        binding.tvLinkTitle.setText(title)
        binding.tvLinkMessage.setText(message)
        binding.linkBusy.isVisible = s.phase != Phase.VERSION_MISMATCH && s.phase != Phase.PERMISSION
        val action = when (s.hint) {
            Hint.USB_PERMISSION, Hint.BT_PERMISSION -> R.string.link_action_allow
            Hint.BT_OFF -> R.string.link_action_bt_on
            Hint.NOT_PAIRED, Hint.MAYBE_UNREGISTERED -> R.string.link_action_bt_settings
            else -> 0
        }
        binding.btnLinkAction.isVisible = action != 0
        if (action != 0) binding.btnLinkAction.setText(action)
    }

    /** 덮기 직전에 누르고 있던 손가락과 키보드를 웹에서 떼어, 이어진 뒤에 조작이 계속되지 않게 한다 */
    private fun coverWeb() {
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        binding.xmlWebView.dispatchTouchEvent(cancel)
        for (i in 0 until binding.popupWebContainer.childCount) binding.popupWebContainer.getChildAt(i).dispatchTouchEvent(cancel)
        cancel.recycle()
        WindowCompat.getInsetsController(activity.window, binding.root).hide(WindowInsetsCompat.Type.ime())
        binding.linkOverlay.visibility = View.VISIBLE
        binding.linkOverlay.requestFocus()
    }

    private fun onAction() {
        when (state.hint) {
            Hint.USB_PERMISSION -> LinkController.requestUsbPermission()
            Hint.BT_PERMISSION -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                bluetoothPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
            }
            Hint.BT_OFF -> enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            Hint.NOT_PAIRED, Hint.MAYBE_UNREGISTERED -> activity.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            else -> Unit
        }
    }

    private fun openAppSettings() {
        activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${activity.packageName}".toUri()))
    }

    private companion object {
        const val BLANK = "about:blank"
        const val NO_PAGE = -1
        const val RETRY_MS = 2_000L
    }
}
