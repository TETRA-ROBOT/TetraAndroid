package com.hyulimrobot.tetra.alert

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 휴대폰을 다시 켜거나 앱을 새 판으로 바꿨을 때 알림 받기를 다시 시작한다 */
class AlertBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> AlertMonitorService.sync(context)
        }
    }
}
