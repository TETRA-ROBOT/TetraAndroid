package com.hyulimrobot.tetra

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Message
import android.view.ViewGroup
import android.webkit.GeolocationPermissions
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebView.WebViewTransport

class TetraChromeClient(private val context: Context) : WebChromeClient() {
    var filePathCallback: ValueCallback<Array<Uri>>? = null

    override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
        super.onGeolocationPermissionsShowPrompt(origin, callback)
        val useGeolocation = PreferenceHelper.getUseGeolocation(context)
        callback?.invoke(origin, useGeolocation, false)
    }

    override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
        val newWebView = WebView(view.context)
        newWebView.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT)
        newWebView.settings.domStorageEnabled = true
        val transport = resultMsg.obj as WebViewTransport
        transport.webView = newWebView
        resultMsg.sendToTarget()
        return true
    }

    override fun onShowFileChooser(webView: WebView?, filePathCallback: ValueCallback<Array<Uri>>?, fileChooserParams: FileChooserParams?): Boolean {
        LogUtil.d("onShowFileChooser")
        if (this.filePathCallback != null) {
            this.filePathCallback!!.onReceiveValue(null)
            this.filePathCallback = null
        }
        this.filePathCallback = filePathCallback

        val intent = Intent(Intent.ACTION_GET_CONTENT)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        intent.putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        intent.type = "image/*"
        (context as Activity).startActivityForResult(intent, 10001)

        return true
    }
}