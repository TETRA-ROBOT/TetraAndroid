package com.hyulimrobot.tetra.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import android.widget.Toast
import com.hyulimrobot.tetra.R

/** PackageInstaller 가 알려 주는 설치 결과 (AppUpdater.install) */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_INSTALL_STATUS) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // 처음 한 번 등 안드로이드가 설치 확인을 물어야 할 때. 앱이 화면에 있을 때라 확인 창을 띄울 수 있다
                val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                } ?: return
                try {
                    context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) {
                    Log.w(TAG, "cannot show install confirmation", e)
                }
            }
            // 성공하면 이 앱이 곧 새 판으로 바뀌며 닫힌다. 사용자가 취소한 것은 따로 알리지 않는다
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Unit
            else -> {
                val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                Log.w(TAG, "update install failed: status=$status $detail")
                val message = if (status == PackageInstaller.STATUS_FAILURE_CONFLICT || status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE) {
                    // 개발용으로 다른 키로 서명한 판이 깔려 있을 때 등
                    context.getString(R.string.update_failed_signature)
                } else {
                    context.getString(R.string.update_install_failed, detail ?: status.toString())
                }
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object {
        const val ACTION_INSTALL_STATUS = "com.hyulimrobot.tetra.UPDATE_INSTALL_STATUS"
        private const val TAG = "UpdateInstall"
    }
}
