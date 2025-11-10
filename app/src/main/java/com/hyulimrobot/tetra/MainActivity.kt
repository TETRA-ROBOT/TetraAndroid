package com.hyulimrobot.tetra

import android.annotation.SuppressLint
import android.content.*
import android.content.pm.PackageManager
import android.content.res.Configuration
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
import androidx.appcompat.app.AlertDialog
import com.hyulimrobot.tetra.databinding.ActivityMainBinding
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import java.net.*
import java.util.*
import kotlin.collections.ArrayList
import androidx.core.view.isGone
import androidx.core.content.edit

class MainActivity : AppCompatActivity() {
    private lateinit var _binding: ActivityMainBinding
    private val binding get() = _binding

    private lateinit var tetraChromeClient: TetraChromeClient

    private var ipScanDialog: AlertDialog? = null
    private var savedIpListDialog: AlertDialog? = null
    private val foundIps = ArrayList<String>()
    private lateinit var ipListAdapter: ArrayAdapter<String>
    private val healthCheckCalls = ArrayList<Call<Void>>()
    private var scanCompletedCount = 0
    private var progressText: TextView? = null
    private var progressBar: ProgressBar? = null

    private var healthCheckCall: Call<Void>? = null

    private val port = 80
    private val locationPermissionRequestCode = 1001

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        _binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        checkLocationPermission()
        
        initOrientation()

        setupIpConnectionView()

        initWebView()

        val onBackPressedCallback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.xmlWebView.canGoBack()) {
                    binding.xmlWebView.goBack()
                } else if (binding.ipSection.isGone) {
                    binding.ipSection.visibility = View.VISIBLE
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, onBackPressedCallback)
    }

    override fun onResume() {
        super.onResume()
        updateWifiInfo()
        setupIpConnectionView() // Refresh IP list on resume
    }
    
    private fun initOrientation(){
        requestedOrientation = if (PreferenceHelper.getIsLandscape(this)) {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
    }

    private fun setupIpConnectionView() {
        val ipPrefix = ipAddress().substringBeforeLast('.')

        val allSavedIps = getSavedIps()
        val filteredIps = allSavedIps.filter { it.startsWith(ipPrefix) }.toMutableList()

        val lastConnectedIp = PreferenceHelper.getServerIp(this)
        if (lastConnectedIp.isNotEmpty() && filteredIps.contains(lastConnectedIp)) {
            setIpToEditText(lastConnectedIp)
        } else if (filteredIps.isNotEmpty()) {
            setIpToEditText(filteredIps.last())
        }

        binding.btnIpList.isEnabled = filteredIps.isNotEmpty()
        binding.btnIpList.setOnClickListener {
            showSavedIpListDialog(filteredIps)
        }

        binding.btnScan.setOnClickListener {
            startIpScan()
        }

        binding.btnConnect.setOnClickListener {
            handleIpConnection()
        }

        binding.btnOrientation.setOnClickListener {
            toggleOrientation()
        }

        binding.etIp4.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                handleIpConnection()
                return@setOnEditorActionListener true
            }
            false
        }
    }

    private fun toggleOrientation() {
        val isCurrentlyLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        PreferenceHelper.setIsLandscape(this, !isCurrentlyLandscape)
        initOrientation()
    }

    private fun handleIpConnection(){
        val editText1 = binding.etIp1
        val editText2 = binding.etIp2
        val editText3 = binding.etIp3
        val editText4 = binding.etIp4
        if (checkEtRange(editText1) && checkEtRange(editText2) && checkEtRange(editText3) && checkEtRange(editText4)) {
            val ip = "${editText1.text}.${editText2.text}.${editText3.text}.${editText4.text}"
            healthCheck(ip)
        } else {
            Toast.makeText(this, "IP 주소를 올바르게 입력해주세요.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun checkLocationPermission() {
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION), locationPermissionRequestCode)
        } else {
            updateWifiInfo()
        }
    }

    private fun updateWifiInfo() {
        val locationManager = getSystemService(LOCATION_SERVICE) as LocationManager
        val isLocationEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            locationManager.isLocationEnabled
        } else {
            locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) || locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }

        if (!isLocationEnabled) {
            "wifi 연결 없음 (위치 서비스 비활성화)".also { binding.tvWifiInfo.text = it }
            Toast.makeText(this, "Wi-Fi 정보를 가져오려면 위치 서비스를 활성화해야 합니다.", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            return
        }

        val connectivityManager = applicationContext.getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val wifiManager = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager

        val network = connectivityManager.activeNetwork
        val capabilities = connectivityManager.getNetworkCapabilities(network)
        val isWifiConnected = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

        var ssid: String? = null
        if (isWifiConnected) {
            @Suppress("DEPRECATION")
            val wifiInfo = wifiManager.connectionInfo
            ssid = wifiInfo.ssid
        }

        ssid = ssid?.removeSurrounding("\"")

        if (!ssid.isNullOrEmpty() && ssid != "<unknown ssid>") {
            val ip = ipAddress()
            "WiFi: $ssid ($ip)".also { binding.tvWifiInfo.text = it }
        } else {
            "wifi 연결 없음".also { binding.tvWifiInfo.text = it }
        }
    }

    private fun openWebView(ip: String) {
        binding.xmlWebView.loadUrl("http://$ip:$port")
        binding.ipSection.visibility = View.GONE
    }

    private fun healthCheck(ip: String) {
        val loading = setProgressDialog(this, "서버에 연결하는 중... $ip")
        loading.show()

        val api = TetraAPI.create(ip, port)
        healthCheckCall = api.healthCheck()
        healthCheckCall?.enqueue(object : Callback<Void> {
            override fun onResponse(call: Call<Void>, response: Response<Void>) {
                healthCheckCall = null
                loading.dismiss()
                if (response.isSuccessful && response.code() == 200) {
                    LogUtil.d("success")
                    PreferenceHelper.setServerIp(this@MainActivity, ip)
                    addSavedIp(ip)
                    runOnUiThread {
                        openWebView(ip)
                    }
                } else {
                    LogUtil.e("code = ${response.code()}, message = ${response.message()}")
                    Toast.makeText(this@MainActivity, "연결 실패: IP 주소와 로봇 상태를 확인하세요.", Toast.LENGTH_SHORT).show()
                }
            }

            override fun onFailure(call: Call<Void>, t: Throwable) {
                healthCheckCall = null
                if (!call.isCanceled) {
                    loading.dismiss()
                    LogUtil.e("onFailure t = ${t.localizedMessage} url = ${call.request().url}")
                    Toast.makeText(this@MainActivity, "연결 실패: 네트워크 상태를 확인하세요.", Toast.LENGTH_SHORT).show()
                }
            }
        })
    }

    private fun startIpScan() {
        if (NetworkUtil.getConnectivityStatus(this@MainActivity) != NetworkUtil.TYPE_WIFI) {
            Toast.makeText(this@MainActivity, "Wi-Fi에 연결되어 있는지 확인해주세요.", Toast.LENGTH_SHORT).show()
            return
        }

        val myIp = ipAddress()
        if (myIp.isEmpty()) {
            Toast.makeText(this@MainActivity, "IP 주소를 가져올 수 없습니다.", Toast.LENGTH_SHORT).show()
            return
        }

        val ipPrefix = myIp.substringBeforeLast('.') + "."

        showIpScanResultDialog()

        cancelIpScan()
        scanCompletedCount = 0

        for (i in 1..254) {
            val targetIp = ipPrefix + i
            healthCheckForScan(targetIp)
        }
    }

    private fun healthCheckForScan(ip: String) {
        val api = TetraAPI.create(ip, port)
        val call = api.healthCheck()
        healthCheckCalls.add(call)

        call.enqueue(object : Callback<Void> {
            override fun onResponse(call: Call<Void>, response: Response<Void>) {
                if (response.isSuccessful && response.code() == 200) {
                    runOnUiThread {
                        if (foundIps.isEmpty() || foundIps.first() == "없음") {
                            foundIps.clear()
                        }
                        if (!foundIps.contains(ip)) {
                            foundIps.add(ip)
                            ipListAdapter.notifyDataSetChanged()
                        }
                    }
                }
                updateScanProgress()
            }

            override fun onFailure(call: Call<Void>, t: Throwable) {
                updateScanProgress()
            }
        })
    }

    private fun updateScanProgress() {
        runOnUiThread {
            scanCompletedCount++
            "검색 중... ($scanCompletedCount/254)".also { progressText?.text = it }
            progressBar?.progress = scanCompletedCount

            if (scanCompletedCount == 254) {
                progressBar?.visibility = View.GONE
                progressText?.text = "검색 완료"
                if (foundIps.isEmpty()) {
                    foundIps.add("없음")
                    ipListAdapter.notifyDataSetChanged()
                }
            }
        }
    }

    private fun cancelIpScan() {
        healthCheckCalls.forEach { it.cancel() }
        healthCheckCalls.clear()
    }

    private fun showIpScanResultDialog() {
        foundIps.clear()
        ipListAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, foundIps)

        val ll = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 50, 50, 50)
            setBackgroundColor(getThemeColor())
        }

        progressText = TextView(this).apply {
            "검색 중... (0/254)".also { text = it }
            setPadding(0, 0, 0, 20)
        }
        ll.addView(progressText)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 254
        }
        ll.addView(progressBar)

        val listView = ListView(this)
        listView.adapter = ipListAdapter
        listView.setOnItemClickListener { _, _, position, _ ->
            val selectedIp = foundIps[position]
            if (selectedIp != "없음") {
                setIpToEditText(selectedIp)
                ipScanDialog?.dismiss()
            }
        }
        ll.addView(listView)

        val builder = AlertDialog.Builder(this)
            .setTitle("검색된 IP 목록")
            .setView(ll)
            .setNegativeButton("닫기") { dialog, _ -> dialog.dismiss() }

        ipScanDialog = builder.create()
        ipScanDialog?.setOnDismissListener { cancelIpScan() }
        ipScanDialog?.show()
    }

    private fun showSavedIpListDialog(savedIps: List<String>) {
        val reversedIps = savedIps.reversed()
        val ipListAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, reversedIps)

        val listView = ListView(this).apply {
            setBackgroundColor(getThemeColor())
        }
        listView.adapter = ipListAdapter
        listView.setOnItemClickListener { _, _, position, _ ->
            val selectedIp = reversedIps[position]
            setIpToEditText(selectedIp)
            savedIpListDialog?.dismiss()
        }

        val builder = AlertDialog.Builder(this)
            .setTitle("저장된 IP 목록")
            .setView(listView)
            .setNegativeButton("닫기") { dialog, _ -> dialog.dismiss() }

        savedIpListDialog = builder.create()
        savedIpListDialog?.show()
    }

    private fun setIpToEditText(ip: String) {
        val ipArray = ip.split(".")
        if (ipArray.size == 4) {
            binding.etIp1.setText(ipArray[0])
            binding.etIp2.setText(ipArray[1])
            binding.etIp3.setText(ipArray[2])
            binding.etIp4.setText(ipArray[3])
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun initWebView() {
        WebView.setWebContentsDebuggingEnabled(true)
        tetraChromeClient = TetraChromeClient(this)
        binding.xmlWebView.apply {
            setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            scrollBarStyle = WebView.SCROLLBARS_OUTSIDE_OVERLAY
            isScrollbarFadingEnabled = true
            webChromeClient = tetraChromeClient
            webViewClient = TetraWebViewClient(this@MainActivity)
            settings.apply {
                cacheMode = WebSettings.LOAD_DEFAULT
                javaScriptEnabled = true
                domStorageEnabled = true
                loadWithOverviewMode = true
                useWideViewPort = true
                defaultTextEncodingName = "UTF-8"
                javaScriptCanOpenWindowsAutomatically = true
                setGeolocationEnabled(true)
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                userAgentString += ";Tetra_Android"
                builtInZoomControls = true
                displayZoomControls = false
                setSupportZoom(true)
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
                if (Integer.parseInt(et.text.toString()) > 255) {
                    et.error = "255 이하로 입력"
                    false
                } else {
                    et.error = null
                    true
                }
            } catch (_: NumberFormatException) {
                et.error = "숫자만 입력"
                false
            }
        } else {
            et.error = "필수 입력"
            false
        }
    }

    private fun getSavedIps(): MutableList<String> {
        val prefs = getSharedPreferences("SAVED_IPS", MODE_PRIVATE)
        val ipSet = prefs.getStringSet("ip_list", emptySet()) ?: emptySet()
        return ArrayList(ipSet.sorted())
    }

    private fun addSavedIp(ip: String) {
        val savedIps = getSavedIps()
        if (savedIps.contains(ip)) {
            savedIps.remove(ip)
        }
        savedIps.add(ip)

        getSharedPreferences("SAVED_IPS", MODE_PRIVATE).edit {
            putStringSet("ip_list", savedIps.toSet())
        }
    }

    @SuppressLint("ResourceType")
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
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER }
        }

        ll.addView(progressBar)
        ll.addView(tvText)

        val builder = AlertDialog.Builder(context)
            .setTitle("연결 중")
            .setCancelable(false)
            .setView(ll)
            .setNegativeButton("취소") { _, _ ->
                healthCheckCall?.cancel()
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

    private fun getThemeColor(): Int {
        val typedValue = TypedValue()
        theme.resolveAttribute(R.attr.backgroundColor, typedValue, true)
        return typedValue.data
    }


    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)

        when (requestCode) {
            locationPermissionRequestCode -> {
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    updateWifiInfo()
                } else {
                    Toast.makeText(this, "Wi-Fi SSID를 가져오려면 위치 권한이 필요합니다.", Toast.LENGTH_LONG).show()
                    "wifi 연결 없음 (권한 거부됨)".also { binding.tvWifiInfo.text = it }
                }
            }
        }
    }
}