package com.hyulimrobot.tetra

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Message
import android.webkit.GeolocationPermissions
import android.webkit.JsResult
import android.webkit.MimeTypeMap
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebView.WebViewTransport

class TetraChromeClient(
    private val context: Context,
    private val windowHost: WindowHost
) : WebChromeClient() {
    var filePathCallback: ValueCallback<Array<Uri>>? = null

    /** 웹 페이지가 연 새 창(window.open, target=_blank)을 앱 화면에 띄우고 닫는 쪽 */
    interface WindowHost {
        fun createPopupWindow(): WebView
        fun closePopupWindow(window: WebView)
        fun onWindowTitle(window: WebView, title: String?)
        fun onLoadProgress(window: WebView, percent: Int)
        /** 앱이 페이지를 치우는 중이라 웹의 나가기 확인을 묻지 않아야 하는지 */
        fun isLeavingPage(): Boolean
        /** @return 파일을 고를 앱이 없으면 false */
        fun openFileChooser(intent: Intent): Boolean
    }

    override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
        super.onGeolocationPermissionsShowPrompt(origin, callback)
        val useGeolocation = PreferenceHelper.getUseGeolocation(context)
        callback?.invoke(origin, useGeolocation, false)
    }

    override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
        val newWebView = windowHost.createPopupWindow()
        val transport = resultMsg.obj as WebViewTransport
        transport.webView = newWebView
        resultMsg.sendToTarget()
        return true
    }

    override fun onCloseWindow(window: WebView) {
        windowHost.closePopupWindow(window)
    }

    override fun onReceivedTitle(view: WebView, title: String?) {
        super.onReceivedTitle(view, title)
        windowHost.onWindowTitle(view, title)
    }

    override fun onProgressChanged(view: WebView, newProgress: Int) {
        windowHost.onLoadProgress(view, newProgress)
    }

    override fun onJsBeforeUnload(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
        if (!windowHost.isLeavingPage()) return false
        result.confirm()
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
        // 웹이 받는 형식(MIME)만 보인다. ".yaml" 같은 확장자는 MIME 으로 바꿀 수 없으면 모든 파일을 보인다
        val accepts = fileChooserParams?.acceptTypes.orEmpty().flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }
        val mimes = accepts.map { if (it.startsWith(".")) MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.drop(1).lowercase()) else it }
        intent.type = "*/*"
        if (mimes.isNotEmpty() && null !in mimes) intent.putExtra(Intent.EXTRA_MIME_TYPES, mimes.filterNotNull().toTypedArray())
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
        if (!windowHost.openFileChooser(intent)) onFileChosen(null)

        return true
    }

    /** 고른 파일을 웹에 넘긴다. 취소도 꼭 알려야 다음에 다시 고를 수 있다 */
    fun onFileChosen(data: Intent?) {
        val clip = data?.clipData
        val uris = when {
            clip != null -> (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
            else -> listOfNotNull(data?.data)
        }
        filePathCallback?.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
        filePathCallback = null
    }
}