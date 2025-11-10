package com.hyulimrobot.tetra

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

class PreferenceHelper {
    companion object {
        private const val DEFAULT_PREF_NAME = "TETRA"

        private const val KEY_SERVER_IP = "serverIp"
        private const val KEY_IS_LANDSCAPE = "isLandscape"

        // 안전한 편집 헬퍼 (이름이 SharedPreferences.edit()와 충돌하지 않게 내부 확장 사용)
        private inline fun SharedPreferences.modify(action: (SharedPreferences.Editor) -> Unit) {
            this.edit {
                action(this)
            }
        }

        // put overloads
        operator fun SharedPreferences.set(key: String, value: String?) {
            modify { it.putString(key, value) }
        }

        operator fun SharedPreferences.set(key: String, value: Int) {
            modify { it.putInt(key, value) }
        }

        operator fun SharedPreferences.set(key: String, value: Float) {
            modify { it.putFloat(key, value) }
        }

        operator fun SharedPreferences.set(key: String, value: Long) {
            modify { it.putLong(key, value) }
        }

        operator fun SharedPreferences.set(key: String, value: Boolean) {
            modify { it.putBoolean(key, value) }
        }

        operator fun SharedPreferences.set(key: String, value: Set<String>?) {
            modify { it.putStringSet(key, value) }
        }

        // get overloads
        operator fun SharedPreferences.get(key: String, defaultValue: String?): String? {
            return getString(key, defaultValue)
        }

        operator fun SharedPreferences.get(key: String, defaultValue: Int): Int {
            return getInt(key, defaultValue)
        }

        operator fun SharedPreferences.get(key: String, defaultValue: Boolean): Boolean {
            return getBoolean(key, defaultValue)
        }

        operator fun SharedPreferences.get(key: String, defaultValue: Float): Float {
            return getFloat(key, defaultValue)
        }

        operator fun SharedPreferences.get(key: String, defaultValue: Long): Long {
            return getLong(key, defaultValue)
        }

        operator fun SharedPreferences.get(key: String, defaultValue: Set<String>?): Set<String>? {
            return getStringSet(key, defaultValue)
        }

        // SharedPreferences 인스턴스 획득
        private operator fun invoke(context: Context): SharedPreferences =
            context.getSharedPreferences(DEFAULT_PREF_NAME, Context.MODE_PRIVATE)

        // 외부 접근 메서드 (예시)
        fun getServerIp(context: Context): String {
            return this(context)[KEY_SERVER_IP, ""] ?: ""
        }

        fun setServerIp(context: Context, value: String) {
            this(context)[KEY_SERVER_IP] = value
        }

        fun getIsLandscape(context: Context): Boolean {
            return this(context)[KEY_IS_LANDSCAPE, true]
        }

        fun setIsLandscape(context: Context, value: Boolean) {
            this(context)[KEY_IS_LANDSCAPE] = value
        }
    }
}