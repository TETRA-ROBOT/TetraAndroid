package kr.co.codecraft.wheelchair

import android.Manifest
import android.annotation.SuppressLint
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.appcompat.app.AppCompatActivity
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.*
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import kr.co.codecraft.wheelchair.databinding.ActivityMainBinding
import kr.co.codecraft.wheelchair.databinding.AlertdialogEdittextBinding
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import java.lang.AssertionError
import java.lang.Thread.sleep
import java.net.*
import java.util.*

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

/*
        if(ip.isEmpty())
            findServerIp()
        else {
            healthCheck(ip)
        }
*/


        /*
        if(!hasRecordPermission()){
            requestRecordPermission()
        }else{
            setupRecord()
        }
        */

//        val wifiManager = getSystemService(Context.WIFI_SERVICE) as WifiManager
//
//        val hotspotIp = intToInetAddress(wifiManager.dhcpInfo.serverAddress)
//        LogUtil.d("hotspotIp? = $hotspotIp")
//
//        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
//        val connectivityManager = getSystemService(ConnectivityManager::class.java)
//        val networkCallback = object : ConnectivityManager.NetworkCallback() {
//            @RequiresApi(Build.VERSION_CODES.Q)
//            override fun onCapabilitiesChanged(
//                network: Network,
//                networkCapabilities: NetworkCapabilities
//            ) {
//                super.onCapabilitiesChanged(network, networkCapabilities)
//
//                val wifiInfo = networkCapabilities.transportInfo as WifiInfo
//            }
//        }

    }

    private fun setupRecord(){
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(p0: Context?, p1: Intent?) {
                val state = p1?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)
                LogUtil.d("audio SCO state= $state")

                if(state == AudioManager.SCO_AUDIO_STATE_CONNECTED){
                    unregisterReceiver(this)
                }
            }

        }, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED).apply {
            addAction(AudioManager.ACTION_SCO_AUDIO_STATE_CHANGED)
        })

        am.startBluetoothSco()
    }

    private fun startRecognizer(){
        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p0: Bundle?) {
                LogUtil.d("onReadyForSpeech")
            }

            override fun onBeginningOfSpeech() {
                LogUtil.d("onBeginningOfSpeech")
            }

            override fun onRmsChanged(p0: Float) {
            }

            override fun onBufferReceived(p0: ByteArray?) {
                LogUtil.d("onBufferReceived")
            }

            override fun onEndOfSpeech() {
                LogUtil.d("onEndOfSpeech")
            }

            override fun onError(p0: Int) {
                LogUtil.d("onError $p0")
                val errorMessage = when(p0){
                    SpeechRecognizer.ERROR_AUDIO -> "ERROR_AUDIO"
                    SpeechRecognizer.ERROR_CLIENT -> "ERROR_CLIENT"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "ERROR_INSUFFICIENT_PERMISSIONS"
                    SpeechRecognizer.ERROR_NETWORK -> "ERROR_NETWORK"
                    SpeechRecognizer.ERROR_NO_MATCH -> "ERROR_NO_MATCH"
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "ERROR_RECOGNIZER_BUSY"
                    SpeechRecognizer.ERROR_SERVER -> "ERROR_SERVER"
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "ERROR_SPEECH_TIMEOUT"
                    else -> "기타 에러 errorCode = $p0"
                }

                runOnUiThread {
                    binding.xmlWebView.loadUrl("javascript:callVoiceOrderOutsideError('$errorMessage')")
                }

            }

            override fun onResults(bundle: Bundle?) {
                if(bundle != null) {
                    val result = bundle.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val rs = arrayOfNulls<String>(result!!.size)
                    result.toArray(rs)

                    for(s in rs) {
                        LogUtil.d("result = $s")
                        binding.xmlWebView.loadUrl("javascript:callVoiceOrderOutside('$s')")
                    }
                } else {
                    LogUtil.d(" onResult bundle is null")
                }

            }

            override fun onPartialResults(p0: Bundle?) {
                LogUtil.d("onPartialResults")
            }

            override fun onEvent(p0: Int, p1: Bundle?) {
                LogUtil.d("onEvent")
            }

        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 5000)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 5000)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 5000)
        }

        recognizer.startListening(intent)

    }


    override fun onBackPressed() {
        if(binding.xmlWebView.canGoBack()){
            binding.xmlWebView.goBack()
        }else{
            super.onBackPressed()
        }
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
        val ipArray = myIp?.split(".")
        if(ipArray != null) {
            val serverIp = "${ipArray[0]}.${ipArray[1]}.${ipArray[2]}.${++count}"
            useSearching = true
            healthCheck(serverIp, true)
        }
    }

    private fun healthCheck(ip: String, isLoop: Boolean){
        LogUtil.e("checkIP = $ip")
        loadingDialog.dismiss()
        loadingDialog = setProgressDialog(this, "웹서버 검색중.. 자동으로 연결됩니다. $ip").apply {
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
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
                LogUtil.e("onFailure t = ${t.localizedMessage} url = ${call.request().url()}")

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
//        webSettings.cacheMode = WebSettings.LOAD_NO_CACHE

        webSettings.javaScriptEnabled = true //자바스크립트 사용 여부
        webSettings.domStorageEnabled = true //웹뷰내의 localStorage 사용 여부
        webSettings.loadWithOverviewMode = true
        webSettings.useWideViewPort = true
        webSettings.defaultTextEncodingName = "UTF-8"
//        webSettings.setSupportMultipleWindows(true)
//        webSettings.setSupportZoom(true) //줌 사용 여부
        webSettings.javaScriptCanOpenWindowsAutomatically = true //웹뷰내의 JS의 window.open()을 허용할 것인지에 대한 여부
        webSettings.saveFormData = true //폼 입력 값 저장 여부
        webSettings.setGeolocationEnabled(true) //웹뷰내의 위치 정보 사용 여부
        webSettings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW //HTTPS HTTP의 연동, 서로 호출 가능하도록
        webSettings.userAgentString = webSettings.userAgentString + ";Tetra_Android"
        webSettings.builtInZoomControls = true
        webSettings.displayZoomControls = false
        webSettings.setSupportZoom(true)
        webSettings.setAppCacheEnabled(true)
        webSettings.mediaPlaybackRequiresUserGesture = false

        /*
        val javascriptInterface = object : WebInterfaceListener {
            override fun startRecord() {
                runOnUiThread {
                    startRecognizer()
                }
            }
        }

        binding.xmlWebView.addJavascriptInterface(TetraInterfaceListener(javascriptInterface), "wheelchair")
        */
    }

    @Throws(SocketException::class)
    fun ipAddress(): String? {
        //Device에 있는 모든 네트워크에 대해 뺑뺑이를 돕니다.
        var ipAddress = ""
        val en: Enumeration<NetworkInterface> = NetworkInterface.getNetworkInterfaces()
        while (en.hasMoreElements()) {
            val intf: NetworkInterface = en.nextElement()

            //네트워크 중에서 IP가 할당된 넘들에 대해서 뺑뺑이를 한 번 더 돕니다.
            val enumIpAddr: Enumeration<InetAddress> = intf.getInetAddresses()
            while (enumIpAddr.hasMoreElements()) {
                val inetAddress: InetAddress = enumIpAddr.nextElement()

                //네트워크에는 항상 Localhost 즉, 루프백(LoopBack)주소가 있으며, 우리가 원하는 것이 아닙니다.
                //IP는 IPv6와 IPv4가 있습니다.
                //IPv6의 형태 : fe80::64b9::c8dd:7003
                //IPv4의 형태 : 123.234.123.123
                //어떻게 나오는지는 찍어보세요.
                if (inetAddress.isLoopbackAddress()) {
                    Log.i(
                        "IPAddress",
                        intf.getDisplayName()
                            .toString() + "(loopback) | " + inetAddress.getHostAddress()
                    )
                } else {
                    Log.i(
                        "IPAddress",
                        intf.getDisplayName().toString() + " | " + inetAddress.getHostAddress()
                    )
                }

                //루프백이 아니고, IPv4가 맞다면 리턴~~~
                if (!inetAddress.isLoopbackAddress() && inetAddress is Inet4Address) {
                    ipAddress = inetAddress.getHostAddress()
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

/*
        editText1.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
            }
            override fun onTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                if(s!!.length>=3) editText2.requestFocus()
            }
            override fun afterTextChanged(s: Editable?) {
                checkEtRange(editText2)
            }
        })
*/

        ll.addView(builderItem.root)

        val builder = AlertDialog.Builder(context)
        builder.setTitle("로봇 IP 연결")
        builder.setCancelable(false)
        // builder.setMessage("test: $ip")
        builder.setView(ll)
        builder.setNeutralButton("자동 검색 후 연결") { dialogInterface: DialogInterface, i: Int ->
            findServerIp()
        }
        builder.setPositiveButton("수동 IP 연결") { dialogInterface: DialogInterface, i: Int ->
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
        tvText.setTextColor(Color.parseColor("#777777"))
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

    val negativeButtonClick = { dialogInterface: DialogInterface, i: Int ->
        useSearching = false
    }

    private fun hasRecordPermission(): Boolean{
        return ActivityCompat.checkSelfPermission(this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestRecordPermission(){
        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 1000)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)

        if(grantResults.isEmpty() || grantResults[0] == PackageManager.PERMISSION_GRANTED){
            //handle permission dinied
        }else{
//            startService()
            setupRecord()
        }
    }

    fun intToInetAddress(hostAddress: Int): InetAddress? {
        val addressBytes = byteArrayOf(
            (0xff and hostAddress).toByte(),
            (0xff and (hostAddress shr 8)).toByte(),
            (0xff and (hostAddress shr 16)).toByte(),
            (0xff and (hostAddress shr 24)).toByte()
        )
        return try {
            InetAddress.getByAddress(addressBytes)
        } catch (e: UnknownHostException) {
            throw AssertionError()
        }
    }

}