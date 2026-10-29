package com.hyulimrobot.tetra

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.webkit.*
import androidx.core.net.toUri
import java.util.Locale


class TetraWebViewClient(
        private val context: Context
    ) : WebViewClient() {
    private var clearHistory = false

    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
        val url = request?.url.toString()
        try{
            LogUtil.w("shouldOverrideUrlLoading >> $url")
            val intent = Intent(Intent.ACTION_VIEW)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val state: Int = NetworkUtil.getConnectivityStatus(context)
            if (state == NetworkUtil.TYPE_NOT_CONNECTED) {
                view?.stopLoading()
                return true
            } else {
                if (url.startsWith("http:") || url.startsWith("https:")) {
                    return false
                } else if (sendIntent(url)) {
                    return true
                } else if (url.lowercase(Locale.ROOT).startsWith("intent:")) {
                    val intent2 = Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                    val existPackage = intent2.getPackage()?.let {
                        context.packageManager.getLaunchIntentForPackage(it)
                    }
                    if(existPackage != null){
                        context.startActivity(intent2)
                    }else{
                        val marketIntent = Intent(Intent.ACTION_VIEW)
                        marketIntent.data = "market://details?id=${intent2.getPackage()}".toUri()
                        context.startActivity(marketIntent)
                    }
                    return true
                } else if (url.lowercase(Locale.ROOT).startsWith("market:")){
                    val intent2 = Intent(Intent.ACTION_VIEW)
                    intent2.data = url.toUri()
                    context.startActivity(intent2)
                }
            }
        } catch (e: Exception){
            e.printStackTrace()
        }

        return true
    }

    override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
        val errorCode = error?.errorCode
        val description = error?.description.toString()
        val failingUrl = request?.url.toString()
        LogUtil.w("onReceivedError >> $errorCode / $description")
        if (errorCode == ERROR_UNSUPPORTED_SCHEME) {
            sendIntent(failingUrl)
        }
    }

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        LogUtil.w("onPageStarted >> $url")
    }

    override fun onPageFinished(view: WebView?, url: String?) {
        super.onPageFinished(view, url)
        LogUtil.w("onPageFinished >> $url")
        view?.evaluateJavascript(WebDownloadHelper.INJECT_SCRIPT, null)
        if (clearHistory) {
            view?.clearHistory()
            clearHistory = false
        }
    }

    private fun sendIntent(url: String): Boolean {
        if (url.startsWith("sms") || url.startsWith("mailto") || url.startsWith("tel")) {
            val sendIntent = Intent(Intent.ACTION_VIEW)
            sendIntent.data = url.toUri()
            context.startActivity(sendIntent)
            return true
        }
        return false
    }

}