package com.hyulimrobot.tetra

import android.annotation.SuppressLint
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioManager
import androidx.appcompat.app.AppCompatActivity
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import com.hyulimrobot.tetra.databinding.ActivityMainBinding
import com.hyulimrobot.tetra.databinding.AlertdialogEdittextBinding
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import java.net.*
import java.util.*
import androidx.core.graphics.drawable.toDrawable
import androidx.core.graphics.toColorInt

class MainActivity : AppCompatActivity() {
    private lateinit var _binding: ActivityMainBinding
    private val binding get() = _binding

    private lateinit var tetraChromeClient: TetraChromeClient
    private lateinit var loadingDialog: AlertDialog
    private lateinit var choiceDialog: AlertDialog

    private val port = 80
    private var count = 0

    private var useSearching = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        _binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(_binding.root)

        val ip = PreferenceHelper.serverIp(this)

        loadingDialog = setProgressDialog(this, "웹서버 검색중.. 자동으로 연결됩니다.")
        choiceDialog = setChoiceDialog(this, ip)
        choiceDialog.show()

        initWebView()

        val onBackPressedCallback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.xmlWebView.canGoBack()) {
                    binding.xmlWebView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, onBackPressedCallback)

    }

    @Suppress("DEPRECATION")
    private fun setupRecord(){
        val am = getSystemService(AUDIO_SERVICE) as AudioManager

        registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(p0: Context?, p1: Intent?) {
                val state = p1?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)
                LogUtil.d("audio SCO state= $state")

                if(state == AudioManager.SCO_AUDIO_STATE_CONNECTED){
                    unregisterReceiver(this)
                }
            }

        }, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))

        am.startBluetoothSco()
    }

    private fun openWebView(ip: String){
        binding.xmlWebView.loadUrl("http://$ip:$port")
    }

    private fun findServerIp(){
        if (NetworkUtil.getConnectivityStatus(this@MainActivity) != 1){
            Toast.makeText(this@MainActivity, "와이파이 확인 필요", Toast.LENGTH_SHORT).show()
            val ip = PreferenceHelper.serverIp(this)
            choiceDialog = setChoiceDialog(this, ip)
            choiceDialog.show()
            return
        }

        val myIp = ipAddress()
        val ipArray = myIp.split(".")
        val serverIp = "${ipArray[0]}.${ipArray[1]}.${ipArray[2]}.${++count}"
        useSearching = true
        healthCheck(serverIp, true)
    }

    private fun healthCheck(ip: String, isLoop: Boolean){
        LogUtil.e("checkIP = $ip")
        loadingDialog.dismiss()
        loadingDialog = setProgressDialog(this, "웹서버 검색중.. 자동으로 연결됩니다. $ip").apply {
            window?.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        loadingDialog.show()

        val api = TetraAPI.create(ip, port)
        api.healthCheck().enqueue(object : Callback<Void> {
            override fun onResponse(call: Call<Void>, response: Response<Void>) {
                if(response.isSuccessful){
                    if(response.code() == 200) {
                        LogUtil.d("success")
                        loadingDialog.dismiss()
                        PreferenceHelper.serverIp(this@MainActivity, ip)

                        runOnUiThread{
                            openWebView(PreferenceHelper.serverIp(this@MainActivity))
                        }
                    }else{
                        LogUtil.e("code = ${response.code()}, message = ${response.message()}")
                        retry(ip, isLoop)
                    }
                }else{
                    retry(ip, isLoop)
                }
            }

            override fun onFailure(call: Call<Void>, t: Throwable) {
                LogUtil.e("onFailure t = ${t.localizedMessage} url = ${call.request().url}")

                retry(ip, isLoop)
            }

        })
    }

    private fun retry(ip: String, isLoop: Boolean){
        if(!loadingDialog.isShowing){
            runOnUiThread {
                loadingDialog.show()
            }
        }
        val ipArray = ip.split(".")
        val serverIp = "${ipArray[0]}.${ipArray[1]}.${ipArray[2]}.${++count}"
        if (count < 255 && isLoop && useSearching) {
            healthCheck(serverIp, true)
        }else{
            runOnUiThread {
                loadingDialog.dismiss()
                if (!useSearching && !isLoop)Toast.makeText(this@MainActivity, "ip 및 로봇상태 확인 필요", Toast.LENGTH_SHORT).show()
                else if (!useSearching) Toast.makeText(this@MainActivity, "검색 중지", Toast.LENGTH_SHORT).show()
                else if(isLoop) Toast.makeText(this@MainActivity, "웹서버 검색 실패! 서버상태 확인 필요", Toast.LENGTH_SHORT).show()
                count = 0
                useSearching = false
                choiceDialog.show()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun initWebView() {
        WebView.setWebContentsDebuggingEnabled(true)
        tetraChromeClient = TetraChromeClient(this)
        binding.xmlWebView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        binding.xmlWebView.scrollBarStyle = WebView.SCROLLBARS_OUTSIDE_OVERLAY
        binding.xmlWebView.isScrollbarFadingEnabled = true
        binding.xmlWebView.webChromeClient = tetraChromeClient
        binding.xmlWebView.webViewClient = TetraWebViewClient(this)

        val webSettings = binding.xmlWebView.settings
        webSettings.cacheMode = WebSettings.LOAD_DEFAULT

        webSettings.javaScriptEnabled = true //자바스크립트 사용 여부
        webSettings.domStorageEnabled = true //웹뷰내의 localStorage 사용 여부
        webSettings.loadWithOverviewMode = true
        webSettings.useWideViewPort = true
        webSettings.defaultTextEncodingName = "UTF-8"
        webSettings.javaScriptCanOpenWindowsAutomatically = true //웹뷰내의 JS의 window.open()을 허용할 것인지에 대한 여부
        webSettings.setGeolocationEnabled(true) //웹뷰내의 위치 정보 사용 여부
        webSettings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW //HTTPS HTTP의 연동, 서로 호출 가능하도록
        webSettings.userAgentString += ";Tetra_Android"
        webSettings.builtInZoomControls = true
        webSettings.displayZoomControls = false
        webSettings.setSupportZoom(true)
        webSettings.mediaPlaybackRequiresUserGesture = false

    }

    @Throws(SocketException::class)
    fun ipAddress(): String {
        val ipAddress = ""
        val en: Enumeration<NetworkInterface> = NetworkInterface.getNetworkInterfaces()
        while (en.hasMoreElements()) {
            val networkInterface: NetworkInterface = en.nextElement()

            val enumIpAddress: Enumeration<InetAddress> = networkInterface.inetAddresses
            while (enumIpAddress.hasMoreElements()) {
                val inetAddress: InetAddress = enumIpAddress.nextElement()

                if (inetAddress.isLoopbackAddress) {
                    Log.i(
                        "IPAddress",
                        networkInterface.displayName
                            .toString() + "(loopback) | " + inetAddress.hostAddress
                    )
                } else {
                    Log.i(
                        "IPAddress",
                        networkInterface.displayName.toString() + " | " + inetAddress.hostAddress
                    )
                }

                if (!inetAddress.isLoopbackAddress && inetAddress is Inet4Address) {
                    inetAddress.hostAddress
                }
            }
        }
        return ipAddress
    }

    fun checkEtRange(et: EditText) : Boolean{
        return if (et.text.isNotEmpty()){
            if (Integer.parseInt(et.text.toString()) > 255) {
                et.setText(et.text.substring(0, et.length() - 1))
                et.setSelection(et.length())
                et.requestFocus()
                false
            }else{
                et.clearFocus()
                true
            }
        } else false
    }

    fun setChoiceDialog(context: Context, ip:String): AlertDialog {
        val llPadding = 30
        val ll = LinearLayout(context)
        ll.orientation = LinearLayout.HORIZONTAL
        ll.setPadding(llPadding, llPadding, llPadding, llPadding)
        ll.gravity = Gravity.CENTER

        val builderItem = AlertdialogEdittextBinding.inflate(layoutInflater)
        val editText1 = builderItem.etIp1
        val editText2 = builderItem.etIp2
        val editText3 = builderItem.etIp3
        val editText4 = builderItem.etIp4

        if(ip.isNotEmpty()){
            val ipArray = ip.split(".")
            editText1.setText(ipArray[0])
            editText2.setText(ipArray[1])
            editText3.setText(ipArray[2])
            editText4.setText(ipArray[3])
        }


        ll.addView(builderItem.root)

        val builder = AlertDialog.Builder(context)
        builder.setTitle("로봇 IP 연결")
        builder.setCancelable(false)
        builder.setView(ll)
        builder.setNeutralButton("자동 검색 후 연결") { _: DialogInterface, _: Int ->
            findServerIp()
        }
        builder.setPositiveButton("수동 IP 연결") { _: DialogInterface, _: Int ->
            if(checkEtRange(editText1) && checkEtRange(editText2) && checkEtRange(editText3) && checkEtRange(editText4)){
                healthCheck("${editText1.text}.${editText2.text}.${editText3.text}.${editText4.text}",false)
            }else{
                healthCheck("0.0.0.0",false)
            }
        }


        val dialog = builder.create()
        val window = dialog.window
        if (window != null) {
            val layoutParams = WindowManager.LayoutParams()
            layoutParams.copyFrom(dialog.window?.attributes)
            layoutParams.width = LinearLayout.LayoutParams.WRAP_CONTENT
            layoutParams.height = LinearLayout.LayoutParams.WRAP_CONTENT
            dialog.window?.attributes = layoutParams
        }
        return dialog
    }

    fun setProgressDialog(context: Context, message:String): AlertDialog {
        val llPadding = 30
        val ll = LinearLayout(context)
        ll.orientation = LinearLayout.HORIZONTAL
        ll.setPadding(llPadding, llPadding, llPadding, llPadding)
        ll.gravity = Gravity.CENTER
        var llParam = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT)
        llParam.gravity = Gravity.CENTER
        ll.layoutParams = llParam

        val progressBar = ProgressBar(context)
        progressBar.isIndeterminate = true
        progressBar.setPadding(0, 0, llPadding, 0)
        progressBar.layoutParams = llParam

        llParam = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        llParam.gravity = Gravity.CENTER
        val tvText = TextView(context)
        tvText.text = message
        tvText.setTextColor("#777777".toColorInt())
        tvText.textSize = 20.toFloat()
        tvText.layoutParams = llParam

        ll.addView(progressBar)
        ll.addView(tvText)

        val builder = AlertDialog.Builder(context)
        builder.setTitle("자동 검색 연결")
        builder.setCancelable(false)
        builder.setView(ll)
        builder.setNegativeButton("자동 연결 취소", negativeButtonClick)

        val dialog = builder.create()
        val window = dialog.window
        if (window != null) {
            val layoutParams = WindowManager.LayoutParams()
            layoutParams.copyFrom(dialog.window?.attributes)
            layoutParams.width = LinearLayout.LayoutParams.WRAP_CONTENT
            layoutParams.height = LinearLayout.LayoutParams.WRAP_CONTENT
            dialog.window?.attributes = layoutParams
        }
        return dialog
    }

    val negativeButtonClick = { _: DialogInterface, _: Int ->
        useSearching = false
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)

        if (requestCode == 1000) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                setupRecord()
            } else {
                // 권한이 거부되었을 때 사용자에게 알림 등 처리
                Toast.makeText(this, "음성 녹음 권한이 필요합니다.", Toast.LENGTH_SHORT).show()
            }
        }
    }

}