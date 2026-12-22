package com.hyulimrobot.tetra.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/**
 * GitHub 릴리즈로 앱을 새 판으로 바꾼다 (설정 → 자동 업데이트).
 *
 * 1. `…/releases/latest` 의 이동 주소로 최신 태그를 알아낸다 (ReleaseInfo)
 * 2. 지금 판보다 새것이면 `tetra-<버전>.apk` 를 내려받아 패키지 이름·versionCode 를 확인한다
 * 3. PackageInstaller 로 설치한다. 서명이 다르면 안드로이드가 설치를 거부한다
 *
 * 처음 한 번은 안드로이드가 "이 앱에서 설치 허용" 과 설치 확인을 묻는다. 이 앱이 스스로 설치한 뒤로는
 * (Android 12 이상) 묻지 않고 바로 바뀐다. 설치되면 앱이 닫히므로 다시 열어야 한다.
 */
object AppUpdater {
    private const val UPDATE_DIR = "updates"

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /** 최신 릴리즈. 알아낼 수 없으면 IOException */
    suspend fun fetchLatest(): ReleaseInfo = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(ReleaseInfo.LATEST_URL).head().build()
        client.newBuilder().followRedirects(false).build().newCall(request).execute().use { response ->
            ReleaseInfo.fromLatestRedirect(response.header("Location"))
                ?: throw IOException("latest release not found (HTTP ${response.code})")
        }
    }

    /** 이 앱이 APK 를 설치해도 되는지 ("알 수 없는 앱 설치" 허용) */
    fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    /** "알 수 없는 앱 설치" 를 이 앱에 허용하는 설정 화면 */
    fun installPermissionIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())

    /** 내려받아 둔 APK 를 지운다 (최신 판을 쓰고 있을 때) */
    fun clearDownloads(context: Context) {
        File(context.cacheDir, UPDATE_DIR).listFiles()?.forEach { it.delete() }
    }

    /**
     * APK 를 내려받아 이 앱의 그 판인지 확인한 파일을 준다. 이미 받아 둔 같은 판이 있으면 그대로 쓴다.
     * [onProgress] 는 0~100 (전체 크기를 모르면 부르지 않음).
     */
    suspend fun download(context: Context, info: ReleaseInfo, onProgress: (Int) -> Unit = {}): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, UPDATE_DIR).apply { mkdirs() }
        val target = File(dir, "tetra-${info.versionName}.apk")
        if (target.isFile && isExpectedApk(context, target, info)) return@withContext target
        dir.listFiles()?.forEach { it.delete() }

        val part = File(dir, target.name + ".part")
        val request = Request.Builder().url(info.apkUrl).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("download failed (HTTP ${response.code})")
            val body = response.body
            val total = body.contentLength()
            body.byteStream().use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    var lastPercent = -1
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        done += read
                        if (total > 0) {
                            val percent = (done * 100 / total).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                withContext(Dispatchers.Main) { onProgress(percent) }
                            }
                        }
                    }
                }
            }
        }
        if (!part.renameTo(target)) throw IOException("cannot save ${target.name}")
        if (!isExpectedApk(context, target, info)) {
            target.delete()
            throw IOException("downloaded file is not TETRA ${info.versionName}")
        }
        target
    }

    /** 받은 파일이 이 앱(패키지 이름)의 그 판(versionCode)인지. 서명은 설치할 때 안드로이드가 확인한다 */
    private fun isExpectedApk(context: Context, apk: File, info: ReleaseInfo): Boolean {
        val pm = context.packageManager
        val archive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apk.path, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apk.path, 0)
        } ?: return false
        return archive.packageName == context.packageName && PackageInfoCompat.getLongVersionCode(archive) == info.versionCode.toLong()
    }

    /** 설치를 시작한다. 결과는 UpdateInstallReceiver 로 온다 */
    fun install(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // 이 앱이 설치한 판을 이 앱이 바꿀 때는 확인 없이 설치된다. 아니면 안드로이드가 확인을 묻는다
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("tetra.apk", 0, apk.length()).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }
                val callback = Intent(context, UpdateInstallReceiver::class.java)
                    .setAction(UpdateInstallReceiver.ACTION_INSTALL_STATUS)
                // 설치기가 결과를 extra 로 채워 넣으므로 MUTABLE 이어야 한다 (받는 곳은 이 앱의 receiver 로 고정)
                val pending = PendingIntent.getBroadcast(
                    context, sessionId, callback,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(pending.intentSender)
            }
        } catch (e: Exception) {
            installer.abandonSession(sessionId)
            throw e
        }
    }
}
