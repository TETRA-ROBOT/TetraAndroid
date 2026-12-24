package com.hyulimrobot.tetra

import android.Manifest
import android.annotation.SuppressLint
import android.content.*
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.usb.UsbManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import androidx.appcompat.app.AppCompatActivity
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import com.hyulimrobot.tetra.databinding.ActivityMainBinding
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import java.net.*
import java.util.*
import kotlin.collections.ArrayList
import androidx.core.os.LocaleListCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import kotlinx.coroutines.*
import androidx.lifecycle.lifecycleScope
import com.hyulimrobot.tetra.alert.AlertMonitorService
import com.hyulimrobot.tetra.alert.AlertSettingsActivity
import com.hyulimrobot.tetra.board.BoardTestActivity
import com.hyulimrobot.tetra.link.LinkController
import com.hyulimrobot.tetra.link.LinkScreen
import com.hyulimrobot.tetra.update.AppUpdater
import com.google.android.material.snackbar.Snackbar
import androidx.lifecycle.withResumed

// R import is not needed if package is same

class MainActivity : AppCompatActivity(), TetraChromeClient.WindowHost, TetraWebViewClient.LinkHost, LinkScreen.Host {
    private lateinit var _binding: ActivityMainBinding
    private val binding get() = _binding

    private lateinit var tetraChromeClient: TetraChromeClient
    private val popupWebViews = ArrayList<WebView>()
    private val downloadHelpers = HashMap<WebView, WebDownloadHelper>()
    /** USB·블루투스로 연 웹 화면과 연결 상태 */
    private lateinit var linkScreen: LinkScreen
    private val fileChooser = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        tetraChromeClient.onFileChosen(if (result.resultCode == RESULT_OK) result.data else null)
    }

    private var ipScanDialog: AlertDialog? = null
    private var savedIpListDialog: SavedServerListDialog? = null
    private val savedServers by lazy { SavedServerStore(this) }
    private val foundIps = ArrayList<String>()
    private lateinit var ipListAdapter: ArrayAdapter<String>
    private val healthCheckCalls = ArrayList<Call<RobotInfo>>()
    private val fleetScanCalls = ArrayList<Call<FleetHealth>>()
    private var scanCompletedCount = 0
    private var progressText: TextView? = null
    private var progressBar: ProgressBar? = null

    private var healthCheckCall: Call<RobotInfo>? = null
    private var fleetCheckCall: Call<FleetHealth>? = null
    private var autoConnectCall: Call<RobotInfo>? = null
    private var connectingDialog: AlertDialog? = null
    private var autoConnectTried = false
    // 앱이 연 웹 관제 주소(scheme://host:port). 이 주소의 페이지만 파일 저장(WebDownloadHelper)을 부를 수 있다
    @Volatile private var webOrigin: String? = null

    private val locationPermissionRequestCode = 1001

    // 자동 업데이트 확인·내려받기 (한 번에 하나)
    private var updateJob: Job? = null
    // 설치 허용 설정 화면으로 보냈으면 돌아왔을 때 다시 확인한다
    private var awaitingInstallPermission = false

    private var currentTutorialStep = 0
    private val tutorialSteps = listOf(
        R.id.top_bar to R.string.tutorial_step1,
        R.id.center_layout to R.string.tutorial_step2,
        R.id.btn_scan to R.string.tutorial_step3,
        R.id.btn_ip_list to R.string.tutorial_step3_1,
        R.id.btn_connect to R.string.tutorial_step4,
        R.id.btn_joystick to R.string.tutorial_step5
    )
    private var activeTutorialSteps = tutorialSteps

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // Activity 레벨에서도 확실히 테마 적용 (recreate 시 필요)
        applyThemeMode()

        _binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        LinkController.start(this)
        // USB·블루투스로 쓰는 태블릿에서는 와이파이용 위치 권한·위치 설정 화면이 로봇 화면을 가리지 않게 한다
        val preferLink = LinkController.hasAccessory() || LinkController.robots.last() != null
        if (!preferLink) checkLocationPermission()

        initOrientation()

        setupIpConnectionView()

        initWebView()

        linkScreen = LinkScreen(this, binding, this)
        linkScreen.attach()

        applyWindowInsets()

        // 알림 받기를 켜 두었으면 감시 서비스를 (다시) 띄운다
        AlertMonitorService.sync(this)

        // 테마/언어 변경으로 재생성된 경우에는 자동 접속하지 않음
        if (savedInstanceState == null) {
            // 알림을 눌러 열었으면 그 서버 화면으로 바로 간다
            if (!openUrlFromIntent(intent)) {
                // 우선순위: USB > 블루투스 > 와이파이
                LinkController.activate()
                if (!preferLink) tryAutoConnect()
            }
            // 자동 업데이트를 켜 두었으면 앱을 열 때마다 GitHub 최신 릴리즈를 확인한다
            if (PreferenceHelper.getAutoUpdate(this)) checkForUpdate(manual = false)
        } else if (!LinkController.active) {
            LinkController.activate()
        }

        val onBackPressedCallback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val popup = popupWebViews.lastOrNull()
                if (popup != null && binding.popupSection.isVisible) {
                    if (popup.canGoBack()) popup.goBack() else closePopupWindow(popup)
                } else if (linkScreen.isShowing) {
                    // 덮개가 덮인 동안에는 아래 웹 화면을 움직이지 않는다
                    if (!binding.linkOverlay.isVisible && binding.xmlWebView.canGoBack()) binding.xmlWebView.goBack() else confirmExit()
                } else if (binding.xmlWebView.canGoBack()) {
                    binding.xmlWebView.goBack()
                } else if (binding.ipSection.isGone) {
                    binding.ipSection.visibility = View.VISIBLE
                    binding.linkStatusBar.visibility = View.VISIBLE
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, onBackPressedCallback)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // 앱이 떠 있을 때 케이블을 꽂았다
        if (intent.action == UsbManager.ACTION_USB_ACCESSORY_ATTACHED) {
            cancelWifiAttempts()
            LinkController.activate()
            return
        }
        openUrlFromIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        LinkController.setVisible(true)
    }

    override fun onStop() {
        LinkController.setVisible(false)
        super.onStop()
    }

    override fun onDestroy() {
        linkScreen.detach()
        tetraChromeClient.onFileChosen(null)
        downloadHelpers.values.forEach { it.cancelAll() }
        // 화면이 사라진 뒤에도 페이지가 살아 로봇에 붙어 있지 않게 한다
        (popupWebViews + binding.xmlWebView).forEach {
            (it.parent as? ViewGroup)?.removeView(it)
            it.destroy()
        }
        popupWebViews.clear()
        super.onDestroy()
    }

    private fun cancelWifiAttempts() {
        autoConnectCall?.cancel()
        autoConnectCall = null
        healthCheckCall?.cancel()
        healthCheckCall = null
        fleetCheckCall?.cancel()
        fleetCheckCall = null
        connectingDialog?.dismiss()
    }

    private fun confirmExit() {
        AlertDialog.Builder(this)
            .setTitle(R.string.link_exit_title)
            .setMessage(R.string.link_exit_message)
            .setPositiveButton(R.string.link_exit_ok) { _, _ ->
                LinkController.deactivate()
                finish()
            }
            .setNeutralButton(R.string.link_use_wifi) { _, _ -> showWifiScreen() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---------- USB·블루투스 화면 (link/LinkScreen) ----------

    override fun onLinkPageDiscarded() {
        popupWebViews.toList().forEach { closePopupWindow(it) }
        downloadHelpers.values.forEach { it.cancelAll() }
    }

    override fun onLinkOrigin(origin: String) {
        webOrigin = origin
    }

    override fun showWifiScreen() {
        onLinkPageDiscarded()
        linkScreen.leaveToWifiScreen()
        webOrigin = null
        binding.ipSection.visibility = View.VISIBLE
        checkLocationPermission()
    }

    override fun linkOrigin(): String? = linkScreen.origin

    override fun openExternal(view: WebView, url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, getString(R.string.browser_not_found), Toast.LENGTH_SHORT).show()
        }
        // 외부 주소를 열려고 만든 빈 새 창은 남기지 않는다
        if (view !== binding.xmlWebView && !view.canGoBack() && (view.url == null || view.url == "about:blank" || view.url == url)) {
            view.post { closePopupWindow(view) }
        }
    }

    override fun onPageStarted(view: WebView, url: String?) {
        if (view === binding.xmlWebView) linkScreen.onPageStarted(url)
    }

    override fun onPageFinished(view: WebView, url: String?) {
        if (view === binding.xmlWebView) linkScreen.onPageFinished(url)
    }

    override fun onMainFrameError(view: WebView, url: String) {
        if (view === binding.xmlWebView) linkScreen.onMainFrameError(url)
    }

    override fun onLoadProgress(window: WebView, percent: Int) {
        if (window === binding.xmlWebView) linkScreen.onProgress(percent)
    }

    override fun isLeavingPage(): Boolean = linkScreen.isBlanking

    override fun openFileChooser(intent: Intent): Boolean = try {
        fileChooser.launch(intent)
        true
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, getString(R.string.file_chooser_not_found), Toast.LENGTH_SHORT).show()
        false
    }

    /** 알림이 넘겨준 주소(EXTRA_OPEN_URL)를 웹뷰로 연다. 열었으면 true */
    private fun openUrlFromIntent(intent: Intent?): Boolean {
        if (intent?.action != ACTION_OPEN_URL) return false
        val url = intent.getStringExtra(EXTRA_OPEN_URL) ?: return false
        val uri = runCatching { url.toUri() }.getOrNull() ?: return false
        if (uri.scheme != "http" && uri.scheme != "https") return false
        autoConnectCall?.cancel()
        autoConnectCall = null
        autoConnectTried = true
        // 같은 알림으로 다시 열리지 않게 (화면 회전 등)
        setIntent(Intent(this, MainActivity::class.java))
        linkScreen.leave()
        webOrigin = WebDownloadHelper.originOf(url)
        binding.xmlWebView.loadUrl(url)
        binding.ipSection.visibility = View.GONE
        return true
    }

    override fun onResume() {
        super.onResume()
        updateWifiInfo(showSettings = false) // Don't force settings on every resume
        setupIpConnectionView() // Refresh IP list on resume
        if (awaitingInstallPermission && AppUpdater.canInstall(this)) {
            awaitingInstallPermission = false
            checkForUpdate(manual = false)
        }
    }

    private fun initOrientation(){
        requestedOrientation = if (PreferenceHelper.getIsLandscape(this)) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
    }

    private fun setupIpConnectionView() {
        lifecycleScope.launch {
            val myIp = withContext(Dispatchers.IO) { ipAddress() }
            val allSavedIps = savedServers.addresses()
            
            // 현재 네트워크 정보 업데이트
            val connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = connectivityManager.activeNetwork
            val capabilities = connectivityManager.getNetworkCapabilities(network)
            val isWifi = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            
            val ipPrefix = if (isWifi && myIp.isNotEmpty()) myIp.substringBeforeLast('.') else ""

            // 1. 현재 대역에 맞는 IP 필터링
            var displayIps = allSavedIps.filter { 
                // protocol://ip:port 형식에서 ip 추출
                val ipPart = it.substringAfter("://").substringBefore(':')
                ipPrefix.isNotEmpty() && ipPart.startsWith(ipPrefix) 
            }.toMutableList()

            // 2. 만약 현재 대역에 맞는게 없거나 LTE 상태라면 전체 목록 사용
            if (displayIps.isEmpty()) {
                displayIps = allSavedIps.toMutableList()
            }

            val lastConnectedIp = PreferenceHelper.getServerIp(this@MainActivity)
            if (lastConnectedIp.isNotEmpty()) {
                setIpToEditText(lastConnectedIp)
            } else if (displayIps.isNotEmpty()) {
                setIpToEditText(displayIps.first())
            }

            // 저장된 IP가 하나라도 있으면 버튼 활성화
            binding.btnIpList.isEnabled = allSavedIps.isNotEmpty()
        }

        binding.btnIpList.setOnClickListener {
            showSavedIpListDialog()
        }

        binding.btnScan.setOnClickListener {
            startIpScan()
        }

        binding.btnConnect.setOnClickListener {
            handleIpConnection()
        }

        // 웹 관제 상태와 무관하게 ROSBridge 로 바로 붙으므로 헬스체크 없이 진입
        binding.btnJoystick.setOnClickListener {
            getInputIp()?.let { JoystickActivity.start(this, it) }
        }
        applyJoystickButtonVisibility()

        binding.btnOrientation.setOnClickListener {
            toggleOrientation()
        }

        binding.btnSettings.setOnClickListener {
            showSettingsDialog()
        }

        binding.btnGithub.setOnClickListener {
            openGithub()
        }

        binding.btnTutorial.setOnClickListener {
            startTutorial()
        }

        binding.btnTutorialClose.setOnClickListener {
            hideTutorial()
        }

        binding.btnTutorialNext.setOnClickListener {
            nextTutorial()
        }

        binding.btnTutorialPrev.setOnClickListener {
            prevTutorial()
        }

        binding.etIp4.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                handleIpConnection()
                return@setOnEditorActionListener true
            }
            false
        }
    }

    // targetSdk 35 이상에서는 화면이 상태 표시줄·내비게이션 바 뒤까지 그려진다(edge-to-edge).
    // 웹뷰·IP 입력·팝업을 담은 영역 전체를 바와 화면 구멍(카메라 노치)만큼 줄여 겹치지 않게 하고,
    // 키보드가 올라오면 그만큼 아래를 줄여 웹 화면의 입력칸이 가려지지 않게 한다.
    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.contentRoot) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.updatePadding(
                left = bars.left,
                top = bars.top,
                right = bars.right,
                bottom = maxOf(bars.bottom, ime.bottom)
            )
            // 여기서 다 썼으므로 안쪽 뷰가 같은 여백을 또 더하지 않게 한다
            WindowInsetsCompat.CONSUMED
        }

        // 바 뒤에는 창 배경(밝은 테마는 흰색)이 보이므로 아이콘 색을 배경에 맞춘다
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, binding.root).apply {
            isAppearanceLightStatusBars = !isNight
            isAppearanceLightNavigationBars = !isNight
        }
    }

    private fun toggleOrientation() {
        val isCurrentlyLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        PreferenceHelper.setIsLandscape(this, !isCurrentlyLandscape)
        initOrientation()
    }

    private fun handleIpConnection(){
        val ip = getInputIp() ?: return
        val portText = binding.etPort.text.toString()
        val connectionPort = if (portText.isNotEmpty()) portText.toInt() else 80

        healthCheck(ip, connectionPort)
    }

    /** 입력란의 IP 를 검증해 반환. 잘못되었으면 안내 후 null */
    private fun getInputIp(): String? {
        val editText1 = binding.etIp1
        val editText2 = binding.etIp2
        val editText3 = binding.etIp3
        val editText4 = binding.etIp4

        return if (checkEtRange(editText1) && checkEtRange(editText2) && checkEtRange(editText3) && checkEtRange(editText4)) {
            "${editText1.text}.${editText2.text}.${editText3.text}.${editText4.text}"
        } else {
            Toast.makeText(this, getString(R.string.error_invalid_ip), Toast.LENGTH_SHORT).show()
            null
        }
    }

    /** 웹 관제 헬스체크 실패 시 조이스틱 비상 조작을 제안 */
    private fun offerJoystickFallback(ip: String) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.joystick_fallback_title))
            .setMessage(getString(R.string.joystick_fallback_message))
            .setPositiveButton(getString(R.string.joystick)) { _, _ -> JoystickActivity.start(this, ip) }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun checkLocationPermission() {
        val permissions = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        // Android 17+ 는 LAN 기기 접속에 로컬 네트워크 권한이 필요 (없으면 EPERM)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) {
            permissions.add(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
        val denied = permissions.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (denied.isNotEmpty()) {
            requestPermissions(denied.toTypedArray(), locationPermissionRequestCode)
        } else {
            updateWifiInfo()
        }
    }

    private fun updateWifiInfo(showSettings: Boolean = true) {
        val locationManager = getSystemService(LOCATION_SERVICE) as LocationManager
        val isLocationEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            locationManager.isLocationEnabled
        } else {
            locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) || locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }

        if (!isLocationEnabled) {
            binding.tvWifiInfo.text = getString(R.string.wifi_no_service)
            if (showSettings) {
                Toast.makeText(this, getString(R.string.location_service_required), Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            }
            return
        }

        val connectivityManager = applicationContext.getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val wifiManager = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager

        val network = connectivityManager.activeNetwork
        val capabilities = connectivityManager.getNetworkCapabilities(network)
        val isWifiConnected = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

        var ssid: String? = null
        if (isWifiConnected) {
            @Suppress("DEPRECATION") val wifiInfo = wifiManager.connectionInfo
            ssid = wifiInfo.ssid
        }

        ssid = ssid?.removeSurrounding("\"")

        if (!ssid.isNullOrEmpty() && (ssid != "<unknown ssid>")) {
            lifecycleScope.launch {
                val ip = withContext(Dispatchers.IO) { ipAddress() }
                binding.tvWifiInfo.text = getString(R.string.wifi_info, ssid, ip)
            }
        } else {
            binding.tvWifiInfo.text = getString(R.string.wifi_no_connection)
        }
    }

    private fun openWebView(ip: String, port: Int) {
        val useHttps = PreferenceHelper.getUseHttps(this)
        val protocol = if (useHttps) "https" else "http"
        val url = "$protocol://$ip:$port"
        linkScreen.leave()
        webOrigin = WebDownloadHelper.originOf(url)
        binding.xmlWebView.loadUrl(url)
        binding.ipSection.visibility = View.GONE
    }

    /** 로봇 기본 AP 주소(10.42.0.1:80)가 로봇으로 응답하면 바로 웹 관제로 진입. 실패 시 아무것도 표시하지 않음 */
    private fun tryAutoConnect() {
        // Android 17+ 는 로컬 네트워크 권한이 없으면 실패하므로 권한 허용 후 다시 시도
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN &&
            checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        if (autoConnectTried) return
        autoConnectTried = true

        val ip = AUTO_CONNECT_IP
        val port = AUTO_CONNECT_PORT
        autoConnectCall = TetraAPI.create(ip, port, false).healthCheck()
        autoConnectCall?.enqueue(object : Callback<RobotInfo> {
            override fun onResponse(call: Call<RobotInfo>, response: Response<RobotInfo>) {
                autoConnectCall = null
                // 그 사이 사용자가 직접 접속을 시작했거나 화면이 종료되었으면 무시
                if (isFinishing || isDestroyed || healthCheckCall != null || fleetCheckCall != null || binding.ipSection.isGone) return
                if (response.isSuccessful && response.code() == 200 && response.body() != null) {
                    LogUtil.d("auto connect success ${response.body()}")
                    val fullAddress = "http://$ip:$port"
                    PreferenceHelper.setServerIp(this@MainActivity, fullAddress)
                    savedServers.recordConnected(fullAddress, robotDisplayName(response.body()))
                    setIpToEditText(fullAddress)
                    binding.btnIpList.isEnabled = true
                    openWebView(ip, port)
                } else {
                    LogUtil.d("auto connect skipped code = ${response.code()}")
                }
            }

            override fun onFailure(call: Call<RobotInfo>, t: Throwable) {
                autoConnectCall = null
                LogUtil.d("auto connect skipped t = ${t.localizedMessage}")
            }
        })
    }

    private fun healthCheck(ip: String, port: Int) {
        // 사용자가 직접 접속하면 자동 접속 시도는 중단
        autoConnectCall?.cancel()
        autoConnectCall = null

        val loading = setProgressDialog(this, getString(R.string.connecting_server, "$ip:$port"))
        connectingDialog = loading
        loading.show()

        val useHttps = PreferenceHelper.getUseHttps(this)

        val api = TetraAPI.create(ip, port, useHttps)
        healthCheckCall = api.healthCheck()
        healthCheckCall?.enqueue(object : Callback<RobotInfo> {
            override fun onResponse(call: Call<RobotInfo>, response: Response<RobotInfo>) {
                healthCheckCall = null
                if (response.isSuccessful && response.code() == 200) {
                    LogUtil.d("success")
                    loading.dismiss()
                    onConnectSuccess(ip, port, useHttps, robotDisplayName(response.body()))
                } else {
                    LogUtil.e("code = ${response.code()}, message = ${response.message()}")
                    fleetHealthCheck(api, ip, port, useHttps, loading)
                }
            }

            override fun onFailure(call: Call<RobotInfo>, t: Throwable) {
                healthCheckCall = null
                if (call.isCanceled) return
                LogUtil.e("onFailure t = ${t.localizedMessage} url = ${call.request().url}")
                if (isNoServer(t)) {
                    loading.dismiss()
                    Toast.makeText(this@MainActivity, getString(R.string.error_network_failed), Toast.LENGTH_SHORT).show()
                    offerJoystickFallback(ip)
                } else {
                    // 서버는 응답했지만 싱글관제가 아님 (멀티관제는 /info 에 HTML 을 돌려줌)
                    fleetHealthCheck(api, ip, port, useHttps, loading)
                }
            }
        })
    }

    /** 싱글관제가 아니면 멀티관제(TetraFleetManagement) 서버인지 확인해 웹 관제로 진입 */
    private fun fleetHealthCheck(api: TetraAPI, ip: String, port: Int, useHttps: Boolean, loading: AlertDialog) {
        fleetCheckCall = api.fleetHealthCheck()
        fleetCheckCall?.enqueue(object : Callback<FleetHealth> {
            override fun onResponse(call: Call<FleetHealth>, response: Response<FleetHealth>) {
                fleetCheckCall = null
                loading.dismiss()
                if (response.isSuccessful && response.body()?.isOk == true) {
                    LogUtil.d("fleet success")
                    onConnectSuccess(ip, port, useHttps, getString(R.string.fleet_management))
                } else {
                    LogUtil.e("fleet code = ${response.code()}, message = ${response.message()}")
                    Toast.makeText(this@MainActivity, getString(R.string.error_connection_failed), Toast.LENGTH_SHORT).show()
                    offerJoystickFallback(ip)
                }
            }

            override fun onFailure(call: Call<FleetHealth>, t: Throwable) {
                fleetCheckCall = null
                if (call.isCanceled) return
                loading.dismiss()
                LogUtil.e("fleet onFailure t = ${t.localizedMessage} url = ${call.request().url}")
                Toast.makeText(this@MainActivity, getString(R.string.error_connection_failed), Toast.LENGTH_SHORT).show()
                offerJoystickFallback(ip)
            }
        })
    }

    /** 싱글관제 /info 의 모델로 저장 목록 기본 이름을 짓는다 (TETRA-M). 모델을 모르면 "TETRA" */
    private fun robotDisplayName(info: RobotInfo?): String =
        RecentIpList.modelDisplayName(info?.model) ?: getString(R.string.app_name)

    /** @param defaultName 저장 목록에 처음 넣을 때의 이름 (이미 있으면 사람이 고친 이름을 그대로 둔다) */
    private fun onConnectSuccess(ip: String, port: Int, useHttps: Boolean, defaultName: String) {
        // IP, 포트, 프로토콜을 함께 저장
        val protocol = if (useHttps) "https" else "http"
        val fullAddress = "$protocol://$ip:$port"
        PreferenceHelper.setServerIp(this@MainActivity, fullAddress)
        savedServers.recordConnected(fullAddress, defaultName)
        openWebView(ip, port)
    }

    /** 해당 주소에 서버 자체가 없음 (응답 형식 오류와 구분) */
    private fun isNoServer(t: Throwable): Boolean {
        return t is ConnectException || t is SocketTimeoutException ||
            t is NoRouteToHostException || t is UnknownHostException
    }

    private fun startIpScan() {
        if (NetworkUtil.getConnectivityStatus(this@MainActivity) != NetworkUtil.TYPE_WIFI) {
            Toast.makeText(this@MainActivity, getString(R.string.wifi_required), Toast.LENGTH_SHORT).show()
            return
        }

        lifecycleScope.launch {
            val ipPrefix: String
            if (PreferenceHelper.getUseDefaultWifiRange(this@MainActivity)) {
                val myIp = withContext(Dispatchers.IO) { ipAddress() }
                if (myIp.isEmpty()) {
                    Toast.makeText(this@MainActivity, getString(R.string.error_get_ip), Toast.LENGTH_SHORT).show()
                    return@launch
                }
                ipPrefix = myIp.substringBeforeLast('.') + "."
            } else {
                ipPrefix = PreferenceHelper.getCustomIpRange(this@MainActivity) + "."
            }

            showIpScanResultDialog()

            cancelIpScan()
            scanCompletedCount = 0

            for (i in 1..254) {
                val targetIp = ipPrefix + i
                healthCheckForScan(targetIp)
            }
        }
    }

    private fun healthCheckForScan(ip: String) {
        val scanPort = PreferenceHelper.getScanPort(this)
        val useHttps = PreferenceHelper.getUseHttps(this)
        val api = TetraAPI.create(ip, scanPort, useHttps)
        val call = api.healthCheck()
        healthCheckCalls.add(call)

        val protocol = if (useHttps) "https" else "http"
        call.enqueue(object : Callback<RobotInfo> {
            override fun onResponse(call: Call<RobotInfo>, response: Response<RobotInfo>) {
                if (response.isSuccessful && response.code() == 200) {
                    val info = response.body()
                    val displayText = if (info?.model != null) {
                        "$protocol://$ip:$scanPort  :  ${info.version} - ${info.model}"
                    } else {
                        "$protocol://$ip:$scanPort"
                    }
                    addFoundIp(ip, displayText)
                    updateScanProgress()
                } else {
                    fleetHealthCheckForScan(api, ip, "$protocol://$ip:$scanPort")
                }
            }

            override fun onFailure(call: Call<RobotInfo>, t: Throwable) {
                if (call.isCanceled || isNoServer(t)) {
                    updateScanProgress()
                } else {
                    fleetHealthCheckForScan(api, ip, "$protocol://$ip:$scanPort")
                }
            }
        })
    }

    /** 검색 중 싱글관제가 아닌 서버가 멀티관제인지 확인. 끝나면 진행 상황을 한 번 올림 */
    private fun fleetHealthCheckForScan(api: TetraAPI, ip: String, address: String) {
        val call = api.fleetHealthCheck()
        fleetScanCalls.add(call)
        call.enqueue(object : Callback<FleetHealth> {
            override fun onResponse(call: Call<FleetHealth>, response: Response<FleetHealth>) {
                if (response.isSuccessful && response.body()?.isOk == true) {
                    addFoundIp(ip, "$address  :  ${getString(R.string.fleet_management)}")
                }
                updateScanProgress()
            }

            override fun onFailure(call: Call<FleetHealth>, t: Throwable) {
                updateScanProgress()
            }
        })
    }

    private fun addFoundIp(ip: String, displayText: String) {
        runOnUiThread {
            if (foundIps.isEmpty() || foundIps.first() == getString(R.string.none)) {
                foundIps.clear()
            }
            if (!foundIps.any { it.substringAfter("://").startsWith("$ip:") }) {
                foundIps.add(displayText)
                ipListAdapter.notifyDataSetChanged()
            }
        }
    }

    private fun updateScanProgress() {
        runOnUiThread {
            scanCompletedCount++
            progressText?.text = getString(R.string.scanning_progress, scanCompletedCount)
            progressBar?.progress = scanCompletedCount

            if (scanCompletedCount == 254) {
                progressBar?.visibility = View.GONE
                progressText?.text = getString(R.string.scan_completed)
                if (foundIps.isEmpty()) {
                    foundIps.add(getString(R.string.none))
                    ipListAdapter.notifyDataSetChanged()
                }
            }
        }
    }

    private fun cancelIpScan() {
        healthCheckCalls.forEach { it.cancel() }
        healthCheckCalls.clear()
        fleetScanCalls.forEach { it.cancel() }
        fleetScanCalls.clear()
    }

    private fun showIpScanResultDialog() {
        foundIps.clear()
        // 커스텀 어댑터를 사용하여 글자색 및 리소스 처리
        ipListAdapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, foundIps) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                val text = view.findViewById<TextView>(android.R.id.text1)
                text.setTextColor(resources.getColor(R.color.on_background, null))
                return view
            }
        }

        val ll = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 50, 50, 50)
            setBackgroundColor(getThemeColor())
        }

        progressText = TextView(this).apply {
            text = getString(R.string.scanning_progress, 0)
            setPadding(0, 0, 0, 20)
            setTextColor(resources.getColor(R.color.on_background, null))
        }
        ll.addView(progressText)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 254
        }
        ll.addView(progressBar)

        val listView = ListView(this)
        listView.adapter = ipListAdapter
        listView.setOnItemClickListener { _, _, position, _ ->
            val selectedItem = foundIps[position]
            if (selectedItem != getString(R.string.none)) {
                val selectedIp = selectedItem.split(" ").first()
                setIpToEditText(selectedIp)
                ipScanDialog?.dismiss()
            }
        }
        ll.addView(listView)

        val builder = AlertDialog.Builder(this)
            .setTitle(getString(R.string.scan_result_title))
            .setView(ll)
            .setNegativeButton(getString(R.string.close)) { dialog, _ -> dialog.dismiss() }

        ipScanDialog = builder.create()
        ipScanDialog?.setOnDismissListener { cancelIpScan() }
        ipScanDialog?.show()
    }

    private fun showSavedIpListDialog() {
        savedIpListDialog?.dismiss()
        savedIpListDialog = SavedServerListDialog(
            activity = this,
            store = savedServers,
            backgroundColor = getThemeColor(),
            onSelect = { address -> setIpToEditText(address) },
            onEmptied = { binding.btnIpList.isEnabled = false },
        ).also { it.show() }
    }

    private fun setIpToEditText(fullAddress: String) {
        // 프로토콜 처리 (http:// or https://)
        val useHttps = fullAddress.startsWith("https://")
        PreferenceHelper.setUseHttps(this, useHttps)
        
        val addressWithoutProtocol = if (fullAddress.contains("://")) {
            fullAddress.substringAfter("://")
        } else {
            fullAddress
        }
        
        val parts = addressWithoutProtocol.split(":")
        val ip = parts[0]
        val port = if (parts.size > 1) parts[1] else "80"
        
        val ipArray = ip.split(".")
        if (ipArray.size == 4) {
            binding.etIp1.setText(ipArray[0])
            binding.etIp2.setText(ipArray[1])
            binding.etIp3.setText(ipArray[2])
            binding.etIp4.setText(ipArray[3])
            binding.etPort.setText(port)
        }
    }

    private fun initWebView() {
        WebView.setWebContentsDebuggingEnabled(true)
        tetraChromeClient = TetraChromeClient(this, this)
        configureWebView(binding.xmlWebView)
        binding.btnPopupClose.setOnClickListener {
            popupWebViews.lastOrNull()?.let { closePopupWindow(it) }
        }
    }

    /** 웹 관제가 새 창을 열면(멀티관제의 로봇 화면 등) 화면 위에 새 웹뷰를 쌓아 보여줌 */
    override fun createPopupWindow(): WebView {
        val popup = WebView(this)
        configureWebView(popup)
        popup.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        popupWebViews.lastOrNull()?.visibility = View.GONE
        popupWebViews.add(popup)
        binding.popupWebContainer.addView(popup)
        binding.tvPopupTitle.text = ""
        binding.popupSection.visibility = View.VISIBLE
        return popup
    }

    override fun closePopupWindow(window: WebView) {
        if (!popupWebViews.remove(window)) return
        binding.popupWebContainer.removeView(window)
        downloadHelpers.remove(window)?.cancelAll()
        window.destroy()
        val top = popupWebViews.lastOrNull()
        if (top == null) {
            binding.popupSection.visibility = View.GONE
        } else {
            top.visibility = View.VISIBLE
            binding.tvPopupTitle.text = top.title.orEmpty()
        }
    }

    override fun onWindowTitle(window: WebView, title: String?) {
        if (window === popupWebViews.lastOrNull()) {
            binding.tvPopupTitle.text = title.orEmpty()
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun configureWebView(webView: WebView) {
        webView.apply {
            // 하드웨어 가속 사용 (좌표 오차 방지)
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            scrollBarStyle = WebView.SCROLLBARS_OUTSIDE_OVERLAY
            isScrollbarFadingEnabled = true
            webChromeClient = tetraChromeClient
            webViewClient = TetraWebViewClient(this@MainActivity, this@MainActivity)
            // 웹 관제의 파일 내려받기(CSV·백업 등)를 다운로드 폴더에 저장
            val downloadHelper = WebDownloadHelper(this@MainActivity, this, { webOrigin }) {
                linkScreen.origin != null && LinkController.state.kind == LinkController.Kind.BLUETOOTH
            }
            downloadHelpers[this] = downloadHelper
            setDownloadListener(downloadHelper)
            addJavascriptInterface(downloadHelper, WebDownloadHelper.JS_INTERFACE_NAME)
            settings.apply {
                cacheMode = WebSettings.LOAD_DEFAULT
                javaScriptEnabled = true
                domStorageEnabled = true
                loadWithOverviewMode = true
                useWideViewPort = true
                defaultTextEncodingName = "UTF-8"
                javaScriptCanOpenWindowsAutomatically = true
                // window.open 을 같은 화면에 덮어쓰지 않고 onCreateWindow 로 새 창을 만듦
                setSupportMultipleWindows(true)
                setGeolocationEnabled(PreferenceHelper.getUseGeolocation(this@MainActivity))
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                userAgentString += ";Tetra_Android"
                
                // 화면 배율 및 줌 설정 최적화
                builtInZoomControls = false // 줌 컨트롤 비활성화 (포인터 어긋남 방지)
                displayZoomControls = false
                setSupportZoom(false)
                textZoom = 100 // 시스템 폰트 크기 무시
                
                mediaPlaybackRequiresUserGesture = false
            }
        }
    }

    @Throws(SocketException::class)
    fun ipAddress(): String {
        try {
            val en: Enumeration<NetworkInterface> = NetworkInterface.getNetworkInterfaces()
            while (en.hasMoreElements()) {
                val networkInterface: NetworkInterface = en.nextElement()
                val enumIpAddress: Enumeration<InetAddress> = networkInterface.inetAddresses
                while (enumIpAddress.hasMoreElements()) {
                    val inetAddress: InetAddress = enumIpAddress.nextElement()
                    if (!inetAddress.isLoopbackAddress && inetAddress is Inet4Address) {
                        return inetAddress.hostAddress ?: ""
                    }
                }
            }
        } catch (e: SocketException) {
            LogUtil.e("Failed to get IP Address: ${e.localizedMessage}")
        }
        return ""
    }

    fun checkEtRange(et: EditText): Boolean {
        return if (et.text.isNotEmpty()) {
            try {
                val value = Integer.parseInt(et.text.toString())
                if (value > 255) {
                    et.error = getString(R.string.error_ip_range)
                    false
                } else {
                    et.error = null
                    true
                }
            } catch (_: NumberFormatException) {
                et.error = getString(R.string.error_number_only)
                false
            }
        } else {
            et.error = getString(R.string.error_required)
            false
        }
    }

    fun setProgressDialog(context: Context, message: String): AlertDialog {
        val llPadding = 30
        val ll = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(llPadding, llPadding, llPadding, llPadding)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER }
        }

        val progressBar = ProgressBar(context).apply {
            isIndeterminate = true
            setPadding(0, 0, llPadding, 0)
            layoutParams = ll.layoutParams
        }

        val tvText = TextView(context).apply {
            text = message
            setTextAppearance(android.R.style.TextAppearance_Material_Body1)
            textSize = 20.toFloat()
            setTextColor(resources.getColor(R.color.on_background, null))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER }
        }

        ll.addView(progressBar)
        ll.addView(tvText)

        val builder = AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.connecting))
            .setCancelable(false)
            .setView(ll)
            .setNegativeButton(context.getString(R.string.cancel)) { _, _ ->
                healthCheckCall?.cancel()
                fleetCheckCall?.cancel()
            }

        return builder.create().apply {
            window?.let {
                val layoutParams = WindowManager.LayoutParams()
                layoutParams.copyFrom(it.attributes)
                layoutParams.width = LinearLayout.LayoutParams.WRAP_CONTENT
                layoutParams.height = LinearLayout.LayoutParams.WRAP_CONTENT
                it.attributes = layoutParams
            }
        }
    }

    private fun openGithub() {
        val intent = Intent(Intent.ACTION_VIEW, getString(R.string.github_url).toUri())
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, getString(R.string.browser_not_found), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showSettingsDialog() {
        val dialog = com.google.android.material.bottomsheet.BottomSheetDialog(this, R.style.Theme_Wheelchair_BottomSheetDialog)
        val dialogBinding = com.hyulimrobot.tetra.databinding.DialogSettingsBinding.inflate(layoutInflater)
        dialog.setContentView(dialogBinding.root)

        // 상태바 겹침 방지 및 에지 투 에지 설정
        dialog.window?.let { window ->
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        }

        // 상태바 높이만큼 상단 여백 추가
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(dialogBinding.root) { v, insets ->
            val statusInsets = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars())
            v.updatePadding(top = statusInsets.top)
            insets
        }

        // 테마 설정 초기화
        when (PreferenceHelper.getThemeMode(this)) {
            1 -> dialogBinding.rbLight.isChecked = true
            2 -> dialogBinding.rbDark.isChecked = true
            else -> dialogBinding.rbSystem.isChecked = true
        }

        // 검색 설정 초기화
        dialogBinding.switchDefaultRange.isChecked = PreferenceHelper.getUseDefaultWifiRange(this)
        val savedIpRange = PreferenceHelper.getCustomIpRange(this).split(".")
        dialogBinding.etRange1.setText(savedIpRange.getOrNull(0) ?: "192")
        dialogBinding.etRange2.setText(savedIpRange.getOrNull(1) ?: "168")
        dialogBinding.etRange3.setText(savedIpRange.getOrNull(2) ?: "1")

        // IP 입력 필드 활성화 상태 제어
        val updateIpFields = { isChecked: Boolean ->
            dialogBinding.etRange1.isEnabled = !isChecked
            dialogBinding.etRange2.isEnabled = !isChecked
            dialogBinding.etRange3.isEnabled = !isChecked
            dialogBinding.layoutCustomIp.alpha = if (isChecked) 0.5f else 1.0f
        }
        
        updateIpFields(dialogBinding.switchDefaultRange.isChecked)
        dialogBinding.switchDefaultRange.setOnCheckedChangeListener { _, isChecked ->
            updateIpFields(isChecked)
        }

        // 앱 설정 초기화
        dialogBinding.switchHttps.isChecked = PreferenceHelper.getUseHttps(this)
        dialogBinding.switchGeolocation.isChecked = PreferenceHelper.getUseGeolocation(this)
        dialogBinding.switchShowJoystick.isChecked = PreferenceHelper.getShowJoystick(this)
        dialogBinding.etPort.setText(PreferenceHelper.getScanPort(this).toString())
        dialogBinding.switchEnglish.isChecked = isEnglish()
        dialogBinding.switchAutoUpdate.isChecked = PreferenceHelper.getAutoUpdate(this)
        // 앱 버전은 git 태그에서 계산한 값이다 (app/build.gradle '앱 버전'). 개발판이면 "26.11.1-dev+3-abc1234" 처럼 보인다.
        dialogBinding.tvAppVersion.text = getString(R.string.settings_app_version, BuildConfig.VERSION_NAME)

        // 확인 버튼 처리
        dialogBinding.btnConfirm.setOnClickListener {
            val selectedThemeMode = when {
                dialogBinding.rbLight.isChecked -> 1
                dialogBinding.rbDark.isChecked -> 2
                else -> 0
            }

            val currentThemeMode = PreferenceHelper.getThemeMode(this)
            if (currentThemeMode != selectedThemeMode) {
                PreferenceHelper.setThemeMode(this, selectedThemeMode)
                applyThemeMode()
                // 테마 즉시 반영을 위해 액티비티 재시작
                recreate()
            }

            PreferenceHelper.setUseDefaultWifiRange(this, dialogBinding.switchDefaultRange.isChecked)
            val customRange = "${dialogBinding.etRange1.text}.${dialogBinding.etRange2.text}.${dialogBinding.etRange3.text}"
            PreferenceHelper.setCustomIpRange(this, customRange)
            PreferenceHelper.setUseHttps(this, dialogBinding.switchHttps.isChecked)
            PreferenceHelper.setUseGeolocation(this, dialogBinding.switchGeolocation.isChecked)
            PreferenceHelper.setShowJoystick(this, dialogBinding.switchShowJoystick.isChecked)
            applyJoystickButtonVisibility()
            // 자동 업데이트를 새로 켰으면 바로 한 번 확인한다
            val autoUpdate = dialogBinding.switchAutoUpdate.isChecked
            val autoUpdateTurnedOn = autoUpdate && !PreferenceHelper.getAutoUpdate(this)
            PreferenceHelper.setAutoUpdate(this, autoUpdate)
            if (autoUpdateTurnedOn) checkForUpdate(manual = false)

            // WebView 설정 업데이트
            binding.xmlWebView.settings.setGeolocationEnabled(dialogBinding.switchGeolocation.isChecked)

            if (dialogBinding.switchGeolocation.isChecked) {
                checkLocationPermission()
            }

            val portStr = dialogBinding.etPort.text.toString()
            if (portStr.isNotEmpty()) {
                PreferenceHelper.setScanPort(this, portStr.toInt())
            }
            updateWifiInfo()
            dialog.dismiss()

            // 언어 변경 시 AppCompat 이 액티비티를 자동으로 재생성
            if (dialogBinding.switchEnglish.isChecked != isEnglish()) {
                val tag = if (dialogBinding.switchEnglish.isChecked) "en" else "ko"
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
            }
        }

        dialogBinding.btnCheckUpdate.setOnClickListener {
            dialog.dismiss()
            checkForUpdate(manual = true)
        }
        dialogBinding.btnOpenAlerts.setOnClickListener {
            dialog.dismiss()
            AlertSettingsActivity.start(this)
        }
        dialogBinding.btnOpenBoardTest.setOnClickListener {
            dialog.dismiss()
            BoardTestActivity.start(this)
        }

        // 취소 버튼 처리
        dialogBinding.btnCancel.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    /**
     * GitHub 최신 릴리즈를 확인해 새 판이면 내려받아 설치한다 (update/AppUpdater).
     * [manual] 이면 최신이거나 확인에 실패했을 때도 알린다. 자동이면 새 판이 있을 때만 화면에 보인다.
     */
    private fun checkForUpdate(manual: Boolean) {
        if (updateJob?.isActive == true) return
        updateJob = lifecycleScope.launch {
            if (manual) Toast.makeText(this@MainActivity, R.string.update_checking, Toast.LENGTH_SHORT).show()
            val latest = try {
                AppUpdater.fetchLatest()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.d("update check failed: $e")
                if (manual) Toast.makeText(this@MainActivity, R.string.update_check_failed, Toast.LENGTH_LONG).show()
                return@launch
            }
            if (!latest.isNewerThan(BuildConfig.VERSION_CODE.toLong())) {
                AppUpdater.clearDownloads(this@MainActivity)
                if (manual) {
                    Toast.makeText(this@MainActivity, getString(R.string.update_latest, BuildConfig.VERSION_NAME), Toast.LENGTH_SHORT).show()
                }
                return@launch
            }
            // 처음에는 이 앱에 "알 수 없는 앱 설치" 를 허용해야 한다. 허용하고 돌아오면 다음 확인 때 설치된다
            if (!AppUpdater.canInstall(this@MainActivity)) {
                withResumed { showInstallPermissionDialog() }
                return@launch
            }

            val bar = Snackbar.make(binding.root, getString(R.string.update_downloading, latest.versionName, 0), Snackbar.LENGTH_INDEFINITE)
            bar.show()
            val apk = try {
                AppUpdater.download(this@MainActivity, latest) { percent ->
                    bar.setText(getString(R.string.update_downloading, latest.versionName, percent))
                }
            } catch (e: CancellationException) {
                bar.dismiss()
                throw e
            } catch (e: Exception) {
                bar.dismiss()
                Toast.makeText(this@MainActivity, getString(R.string.update_download_failed, e.message ?: e.toString()), Toast.LENGTH_LONG).show()
                return@launch
            }
            bar.dismiss()
            // 조이스틱 화면 등 다른 화면에 있을 때는 설치(앱이 닫힘)를 이 화면으로 돌아올 때까지 미룬다
            withResumed {
                Toast.makeText(this@MainActivity, getString(R.string.update_installing, latest.versionName), Toast.LENGTH_LONG).show()
                try {
                    AppUpdater.install(this@MainActivity, apk)
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, getString(R.string.update_install_failed, e.message ?: e.toString()), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showInstallPermissionDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.update_permission_title)
            .setMessage(R.string.update_permission_message)
            .setPositiveButton(R.string.update_permission_open) { _, _ ->
                awaitingInstallPermission = true
                try {
                    startActivity(AppUpdater.installPermissionIntent(this))
                } catch (_: ActivityNotFoundException) {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** 현재 화면에 적용된 언어가 영어인지 (앱 언어를 따로 정하지 않았으면 시스템 언어 기준) */
    private fun isEnglish(): Boolean {
        return resources.configuration.locales[0].language == "en"
    }

    private fun getThemeColor(): Int {
        val typedValue = TypedValue()
        theme.resolveAttribute(com.google.android.material.R.attr.colorSurface, typedValue, true)
        return typedValue.data
    }

    /** 첫 화면 조이스틱 버튼은 설정에서 켰을 때만 보인다 (기본 숨김) */
    private fun applyJoystickButtonVisibility() {
        binding.btnJoystick.visibility = if (PreferenceHelper.getShowJoystick(this)) View.VISIBLE else View.GONE
    }

    private fun startTutorial() {
        // 숨긴 버튼(조이스틱)을 가리키는 단계는 건너뛴다
        activeTutorialSteps = tutorialSteps.filter { (viewId, _) -> findViewById<View>(viewId)?.visibility == View.VISIBLE }
        currentTutorialStep = 0
        binding.tutorialLayout.visibility = View.VISIBLE
        updateTutorialStep()
    }

    private fun hideTutorial() {
        binding.tutorialLayout.visibility = View.GONE
    }

    private fun nextTutorial() {
        if (currentTutorialStep < activeTutorialSteps.size - 1) {
            currentTutorialStep++
            updateTutorialStep()
        } else {
            hideTutorial()
        }
    }

    private fun prevTutorial() {
        if (currentTutorialStep > 0) {
            currentTutorialStep--
            updateTutorialStep()
        }
    }

    private fun updateTutorialStep() {
        val (viewId, textResId) = activeTutorialSteps[currentTutorialStep]
        val targetView = findViewById<View>(viewId)
        binding.tutorialView.setTarget(targetView)
        binding.tvTutorialText.text = getString(textResId)

        // Adjust text balloon container position based on target view position
        val location = IntArray(2)
        targetView.getLocationInWindow(location)
        val myLocation = IntArray(2)
        binding.tutorialLayout.getLocationInWindow(myLocation)
        
        val relativeY = location[1] - myLocation[1]
        val viewHeight = targetView.height
        val screenHeight = resources.displayMetrics.heightPixels
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

        val params = binding.tutorialBalloonContainer.layoutParams as RelativeLayout.LayoutParams
        
        // Adjust width for landscape to prevent too long balloon
        if (isLandscape) {
            params.width = (resources.displayMetrics.widthPixels * 0.5).toInt()
        } else {
            params.width = ViewGroup.LayoutParams.WRAP_CONTENT
        }

        if (relativeY + viewHeight > screenHeight / 2) {
            // Target is in bottom half, show text above
            params.removeRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
            params.addRule(RelativeLayout.ALIGN_PARENT_TOP)
            params.topMargin = (relativeY - 400).coerceAtLeast(50)
        } else {
            // Target is in top half, show text below
            params.removeRule(RelativeLayout.ALIGN_PARENT_TOP)
            params.addRule(RelativeLayout.ALIGN_PARENT_TOP) 
            params.topMargin = relativeY + viewHeight + 50
        }
        binding.tutorialBalloonContainer.layoutParams = params

        binding.btnTutorialPrev.visibility = if (currentTutorialStep > 0) View.VISIBLE else View.GONE
        binding.btnTutorialNext.text = if (currentTutorialStep == activeTutorialSteps.size - 1) getString(R.string.close) else getString(R.string.tutorial_next)
    }

    private fun applyThemeMode() {
        val themeMode = PreferenceHelper.getThemeMode(this)
        val mode = when (themeMode) {
            1 -> AppCompatDelegate.MODE_NIGHT_NO
            2 -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        
        // 현재 설정된 모드와 다를 때만 설정 (무한 루프 방지)
        if (AppCompatDelegate.getDefaultNightMode() != mode) {
            AppCompatDelegate.setDefaultNightMode(mode)
        }
    }


    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)

        when (requestCode) {
            locationPermissionRequestCode -> {
                val results = permissions.zip(grantResults.toTypedArray()).toMap()
                when (results[Manifest.permission.ACCESS_LOCAL_NETWORK]) {
                    PackageManager.PERMISSION_DENIED ->
                        Toast.makeText(this, getString(R.string.local_network_permission_required), Toast.LENGTH_LONG).show()
                    PackageManager.PERMISSION_GRANTED -> tryAutoConnect()
                }
                val locationGranted = listOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ).all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
                if (locationGranted) {
                    updateWifiInfo()
                } else {
                    Toast.makeText(this, getString(R.string.location_permission_required), Toast.LENGTH_LONG).show()
                    binding.tvWifiInfo.text = getString(R.string.wifi_denied)
                }
            }
        }
    }

    companion object {
        /** 알림(alert/AlertNotifier)을 눌렀을 때 웹뷰로 열 주소 */
        const val ACTION_OPEN_URL = "com.hyulimrobot.tetra.OPEN_URL"
        const val EXTRA_OPEN_URL = "extra_open_url"

        private const val AUTO_CONNECT_IP = "10.42.0.1"
        private const val AUTO_CONNECT_PORT = 80
    }
}