package kr.co.codecraft.wheelchair

import android.annotation.TargetApi
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.webkit.*


class TetraWebViewClient(
        private val context: Context
    ) : WebViewClient() {
    private var clearHistory = false
    fun setClearHistory(clearHistory: Boolean) {
        this.clearHistory = clearHistory
    }

    @TargetApi(Build.VERSION_CODES.N)
    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
        val url = request?.url.toString()
        try{
            LogUtil.w("shouldOverrideUrlLoading >> $url")
            val intent = Intent(Intent.ACTION_VIEW)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val uri = Uri.parse(url)
            val state: Int = NetworkUtil.getConnectivityStatus(context)
            if (state == NetworkUtil.TYPE_NOT_CONNECTED) {
                view?.stopLoading()
                return true
            } else {
                if (url.startsWith("http:") || url.startsWith("https:")) {
                    return false
                } else if (sendIntent(url)) {
                    return true
                } else if (url.toLowerCase().startsWith("intent:")) {
//                    var intent1: Intent? = null
//                    try {
//                        intent1 = Intent.parseUri(url, 0)
//                    } catch (e: URISyntaxException) {
//                        e.printStackTrace()
//                    }
//                    context.startActivity(intent1)
                    val intent2 = Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                    val existPackage = intent2.getPackage()?.let {
                        context.packageManager.getLaunchIntentForPackage(it)
                    }
                    if(existPackage != null){
                        context.startActivity(intent2)
                    }else{
                        val marketIntent = Intent(Intent.ACTION_VIEW)
                        marketIntent.data = Uri.parse("market://details?id=${intent2.getPackage()}")
                        context.startActivity(marketIntent)
                    }
                    return true
                } else if (url.toLowerCase().startsWith("market:")){
                    val intent2 = Intent(Intent.ACTION_VIEW)
                    intent2.data = Uri.parse(url)
                    context.startActivity(intent2)
                }
            }
        } catch (e: Exception){
            e.printStackTrace()
        }

        return true
    }

    override fun shouldOverrideUrlLoading(view: WebView,url: String): Boolean {
        try{
            LogUtil.w("shouldOverrideUrlLoading >> $url")
            val intent = Intent(Intent.ACTION_VIEW)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val uri = Uri.parse(url)
            val state: Int = NetworkUtil.getConnectivityStatus(context)
            if (state == NetworkUtil.TYPE_NOT_CONNECTED) {
                view.stopLoading()
                return true
            } else {
                if (url.startsWith("http:") || url.startsWith("https:")) {
                    return false
                } else if (sendIntent(url)) {
                    return true
                } else if (url.toLowerCase().startsWith("intent:")) {
//                    var intent1: Intent? = null
//                    try {
//                        intent1 = Intent.parseUri(url, 0)
//                    } catch (e: URISyntaxException) {
//                        e.printStackTrace()
//                    }
//                    context.startActivity(intent1)
                    val intent2 = Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                    val existPackage = intent2.getPackage()?.let {
                        context.packageManager.getLaunchIntentForPackage(it)
                    }
                    if(existPackage != null){
                        context.startActivity(intent2)
                    }else{
                        val marketIntent = Intent(Intent.ACTION_VIEW)
                        marketIntent.data = Uri.parse("market://details?id=${intent2.getPackage()}")
                        context.startActivity(marketIntent)
                    }
                    return true
                } else if (url.toLowerCase().startsWith("market:")){
                    val intent2 = Intent(Intent.ACTION_VIEW)
                    intent2.data = Uri.parse(url)
                    context.startActivity(intent2)
                }
            }
        }catch (e: Exception){
            e.printStackTrace()
        }
        return true
    }

    @TargetApi(Build.VERSION_CODES.N)
    override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
        val errorCode = error?.errorCode
        val description = error?.description.toString()
        val failingUrl = request?.url.toString()
        LogUtil.w("onReceivedError >> $errorCode / $description")
        if (errorCode == ERROR_UNSUPPORTED_SCHEME) {
            sendIntent(failingUrl)
        }
    }

    override fun onReceivedError(view: WebView, errorCode: Int, description: String, failingUrl: String) {
        LogUtil.w("onReceivedError >> $errorCode / $description")
        if (errorCode == ERROR_UNSUPPORTED_SCHEME) {
            sendIntent(failingUrl)
        }
    }

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        LogUtil.w("onPageStarted >> $url")
//        loadingDialog.show()
    }

    override fun onPageFinished(view: WebView?, url: String?) {
        super.onPageFinished(view, url)
        LogUtil.w("onPageFinished >> $url")
//        loadingDialog.dismiss()
        if (clearHistory) {
            view?.clearHistory()
            clearHistory = false
        }
    }


//    override fun shouldInterceptRequest(view: WebView?, url: String?): WebResourceResponse? {
//        return getNewResponse(url!!)
//    }
//
//    override fun shouldInterceptRequest(view: WebView?,request: WebResourceRequest? ): WebResourceResponse? {
//        val url = request!!.url.toString()
//        return getNewResponse(url)
//    }

    private fun sendIntent(url: String): Boolean {
        if (url.startsWith("sms") || url.startsWith("mailto") || url.startsWith("kakaolink") || url.startsWith("tel")) {
            val sendIntent = Intent(Intent.ACTION_VIEW)
            sendIntent.data = Uri.parse(url)
            context.startActivity(sendIntent)
            return true
        }
        return false
    }

}