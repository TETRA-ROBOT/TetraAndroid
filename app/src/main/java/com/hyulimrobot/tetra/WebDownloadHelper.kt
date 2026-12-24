package com.hyulimrobot.tetra

import android.Manifest
import android.app.Activity
import android.app.DownloadManager
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Looper
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.WebView
import android.widget.Toast
import androidx.core.net.toUri
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 웹 관제 화면의 파일 내려받기를 다운로드 폴더에 저장.
 * - blob:/data: 링크(멀티관제 CSV·백업 내보내기 등)는 웹뷰가 처리하지 못하므로 페이지에서 내용을 읽어 [saveBase64] 로 넘겨받음
 * - http(s) 링크는 DownloadManager 로 받음
 * - 자바스크립트 인터페이스는 웹뷰에 열린 모든 페이지에 보이므로, 앱이 연 웹 관제 주소([allowedOrigin])의 페이지일 때만 저장함
 */
class WebDownloadHelper(
    private val activity: Activity,
    private val webView: WebView,
    private val allowedOrigin: () -> String?,
    /** 블루투스로 붙어 있어 큰 파일이 오래 걸리는지 */
    private val isSlowLink: () -> Boolean = { false },
) : DownloadListener {

    override fun onDownloadStart(url: String, userAgent: String?, contentDisposition: String?, mimetype: String?, contentLength: Long) {
        LogUtil.d("onDownloadStart >> $url")
        val fileName = URLUtil.guessFileName(url, contentDisposition, mimetype)
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            // 주입 스크립트가 가로채지 못한 경우(링크를 직접 연 경우 등)
            webView.evaluateJavascript("window.__tetraSaveUrl && window.__tetraSaveUrl(${jsString(url)}, ${jsString(fileName)});", null)
            return
        }
        if (!ensureStoragePermission()) return
        try {
            val request = DownloadManager.Request(url.toUri()).apply {
                setMimeType(mimetype)
                CookieManager.getInstance().getCookie(url)?.let { addRequestHeader("Cookie", it) }
                userAgent?.let { addRequestHeader("User-Agent", it) }
                setTitle(fileName)
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            }
            (activity.getSystemService(Activity.DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
            toast(activity.getString(R.string.download_started, fileName))
            noticeIfSlow()
        } catch (e: Exception) {
            LogUtil.e("download failed: ${e.localizedMessage}")
            toast(activity.getString(R.string.download_failed))
        }
    }

    /** 페이지에서 읽은 파일(data URL)을 저장. 자바스크립트 스레드에서 불리므로 파일 쓰기를 여기서 바로 함 */
    @JavascriptInterface
    fun saveBase64(dataUrl: String, fileName: String, mimeType: String) {
        if (!isTrustedPage()) return
        if (!ensureStoragePermission()) return
        val name = fileName.ifBlank { URLUtil.guessFileName(null, null, mimeType) }
        try {
            val header = dataUrl.substringBefore(',')
            val body = dataUrl.substringAfter(',')
            val bytes = if (header.endsWith(";base64")) {
                Base64.decode(body, Base64.DEFAULT)
            } else {
                // data URL 본문은 퍼센트 인코딩만 쓴다. URLDecoder 는 '+' 를 공백으로 바꿔 CSV 등을 망가뜨림
                Uri.decode(body).toByteArray()
            }
            val mime = mimeType.ifBlank { header.removePrefix("data:").substringBefore(';').ifBlank { "application/octet-stream" } }
            val file = DownloadFile(activity, name, mime)
            val savedName = try {
                file.write(bytes)
                file.finish()
            } catch (e: Exception) {
                file.cancel()
                throw e
            }
            toast(activity.getString(R.string.download_saved, savedName))
        } catch (e: Exception) {
            LogUtil.e("save download failed: ${e.localizedMessage}")
            toast(activity.getString(R.string.download_failed))
        }
    }

    @JavascriptInterface
    fun onDownloadError(message: String) {
        if (!isTrustedPage()) return
        LogUtil.e("web download error: $message")
        toast(activity.getString(R.string.download_failed))
    }

    // ---------- 나눠 받는 저장 (로봇 규격의 "파일 저장"). 예외를 던지면 웹 화면이 실패를 표시한다 ----------

    private val files = HashMap<String, DownloadFile>()

    /** 저장을 시작하고 번호를 돌려준다. 번호는 추측할 수 없어, 뒤의 호출은 번호만 확인한다 */
    @JavascriptInterface
    fun beginFile(name: String, mimeType: String): String {
        check(isTrustedPage()) { "not allowed" }
        check(ensureStoragePermission()) { "storage permission required" }
        val file = DownloadFile(activity, name, mimeType)
        val id = UUID.randomUUID().toString()
        synchronized(files) { files[id] = file }
        noticeIfSlow()
        return id
    }

    @JavascriptInterface
    fun appendFile(id: String, base64: String) {
        val file = synchronized(files) { files[id] } ?: throw IllegalArgumentException("unknown file id")
        try {
            file.write(Base64.decode(base64, Base64.DEFAULT))
        } catch (e: Exception) {
            LogUtil.e("append download failed: ${e.localizedMessage}")
            cancelFile(id)
            throw e
        }
    }

    @JavascriptInterface
    fun finishFile(id: String) {
        val file = synchronized(files) { files.remove(id) } ?: throw IllegalArgumentException("unknown file id")
        try {
            toast(activity.getString(R.string.download_saved, file.finish()))
        } catch (e: Exception) {
            LogUtil.e("finish download failed: ${e.localizedMessage}")
            file.cancel()
            throw e
        }
    }

    @JavascriptInterface
    fun cancelFile(id: String) {
        synchronized(files) { files.remove(id) }?.cancel()
    }

    /** 페이지가 사라져 더 올 것이 없는 파일을 지운다 */
    fun cancelAll() {
        val left = synchronized(files) { files.values.toList().also { files.clear() } }
        left.forEach { it.cancel() }
    }

    private fun noticeIfSlow() {
        if (isSlowLink()) toast(activity.getString(R.string.link_download_slow))
    }

    /** 지금 웹뷰에 열린 페이지가 앱이 연 웹 관제 주소와 같은 출처인지 */
    private fun isTrustedPage(): Boolean {
        val allowed = allowedOrigin()
        val current = currentPageUrl()?.let { originOf(it) }
        if (allowed != null && allowed == current) return true
        LogUtil.w("download interface blocked: page=$current allowed=$allowed")
        return false
    }

    /** 자바스크립트 인터페이스는 별도 스레드에서 불리지만 WebView.getUrl 은 UI 스레드에서만 읽을 수 있음 */
    private fun currentPageUrl(): String? {
        if (Looper.myLooper() == Looper.getMainLooper()) return webView.url
        var url: String? = null
        val latch = CountDownLatch(1)
        activity.runOnUiThread {
            url = webView.url
            latch.countDown()
        }
        return if (latch.await(2, TimeUnit.SECONDS)) url else null
    }

    /** Android 9 이하는 공용 다운로드 폴더에 쓰려면 저장소 권한이 필요 */
    private fun ensureStoragePermission(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return true
        if (activity.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) return true
        activity.runOnUiThread {
            activity.requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), STORAGE_PERMISSION_REQUEST_CODE)
        }
        toast(activity.getString(R.string.storage_permission_required))
        return false
    }

    private fun toast(message: String) {
        activity.runOnUiThread { Toast.makeText(activity, message, Toast.LENGTH_LONG).show() }
    }

    private fun jsString(value: String): String {
        return "'" + value.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n") + "'"
    }

    companion object {
        const val JS_INTERFACE_NAME = "TetraAndroid"
        private const val STORAGE_PERMISSION_REQUEST_CODE = 1002

        /** "scheme://host:port" (기본 포트도 숫자로 채움). http(s) 가 아니면 null */
        fun originOf(url: String): String? {
            val uri = Uri.parse(url)
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
            val host = uri.host?.lowercase(Locale.ROOT) ?: return null
            val port = when {
                uri.port != -1 -> uri.port
                scheme == "http" -> 80
                scheme == "https" -> 443
                else -> return null
            }
            return "$scheme://$host:$port"
        }

        /**
         * 페이지가 열릴 때마다 넣는 스크립트.
         * blob:/data: 링크의 다운로드 클릭을 가로채 내용을 읽어 앱으로 넘김.
         * (멀티관제는 클릭 1초 뒤 blob 을 해제하므로 클릭 시점에 바로 읽어야 함)
         */
        const val INJECT_SCRIPT = """
(function() {
  if (window.__tetraDownloadHooked || !window.$JS_INTERFACE_NAME) return;
  window.__tetraDownloadHooked = true;
  window.__tetraSaveUrl = function(href, name) {
    fetch(href).then(function(r) { return r.blob(); }).then(function(blob) {
      var reader = new FileReader();
      reader.onloadend = function() {
        $JS_INTERFACE_NAME.saveBase64(String(reader.result), name || '', blob.type || '');
      };
      reader.readAsDataURL(blob);
    }).catch(function(err) { $JS_INTERFACE_NAME.onDownloadError(String(err)); });
  };
  document.addEventListener('click', function(e) {
    var a = e.target && e.target.closest ? e.target.closest('a[download]') : null;
    if (!a) return;
    var href = a.href || '';
    if (href.indexOf('blob:') !== 0 && href.indexOf('data:') !== 0) return;
    e.preventDefault();
    window.__tetraSaveUrl(href, a.getAttribute('download'));
  }, true);
})();
"""
    }
}
