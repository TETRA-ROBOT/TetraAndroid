package com.hyulimrobot.tetra

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate

class TetraApp : Application() {
    override fun onCreate() {
        super.onCreate()
        
        // 앱 시작 시 테마 설정 적용
        val themeMode = PreferenceHelper.getThemeMode(this)
        val mode = when (themeMode) {
            1 -> AppCompatDelegate.MODE_NIGHT_NO
            2 -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        AppCompatDelegate.setDefaultNightMode(mode)
    }
}