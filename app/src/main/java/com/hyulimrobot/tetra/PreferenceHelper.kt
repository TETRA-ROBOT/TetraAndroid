package com.hyulimrobot.tetra

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

class PreferenceHelper {
    companion object {
        private const val DEFAULT_PREF_NAME = "TETRA"

        private const val KEY_SERVER_IP = "serverIp"
        private const val KEY_IS_LANDSCAPE = "isLandscape"
        private const val KEY_USE_DEFAULT_WIFI_RANGE = "useDefaultWifiRange"
        private const val KEY_CUSTOM_IP_RANGE = "customIpRange"
        private const val KEY_USE_HTTPS = "useHttps"
        private const val KEY_SCAN_PORT = "scanPort"
        private const val KEY_THEME_MODE = "themeMode"
        private const val KEY_USE_GEOLOCATION = "useGeolocation"
        private const val KEY_SHOW_JOYSTICK = "showJoystickButton"
        private const val KEY_ROSBRIDGE_PORT = "rosbridgePort"
        private const val KEY_CMD_VEL_TOPIC = "cmdVelTopic"
        private const val KEY_JOYSTICK_SPEED = "joystickSpeedPercent"
        private const val KEY_AUTO_UPDATE = "autoUpdate"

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

        fun getUseDefaultWifiRange(context: Context): Boolean {
            return this(context)[KEY_USE_DEFAULT_WIFI_RANGE, true]
        }

        fun setUseDefaultWifiRange(context: Context, value: Boolean) {
            this(context)[KEY_USE_DEFAULT_WIFI_RANGE] = value
        }

        fun getCustomIpRange(context: Context): String {
            return this(context)[KEY_CUSTOM_IP_RANGE, "192.168.1"] ?: "192.168.1"
        }

        fun setCustomIpRange(context: Context, value: String) {
            this(context)[KEY_CUSTOM_IP_RANGE] = value
        }

        fun getUseHttps(context: Context): Boolean {
            return this(context)[KEY_USE_HTTPS, false]
        }

        fun setUseHttps(context: Context, value: Boolean) {
            this(context)[KEY_USE_HTTPS] = value
        }

        fun getScanPort(context: Context): Int {
            return this(context)[KEY_SCAN_PORT, 80]
        }

        fun setScanPort(context: Context, value: Int) {
            this(context)[KEY_SCAN_PORT] = value
        }

        fun getThemeMode(context: Context): Int {
            return this(context)[KEY_THEME_MODE, 0]
        }

        fun setThemeMode(context: Context, value: Int) {
            this(context)[KEY_THEME_MODE] = value
        }

        fun getUseGeolocation(context: Context): Boolean {
            return this(context)[KEY_USE_GEOLOCATION, true]
        }

        fun setUseGeolocation(context: Context, value: Boolean) {
            this(context)[KEY_USE_GEOLOCATION] = value
        }

        /** 첫 화면의 조이스틱 버튼을 보일지. 웹 관제의 수동 조종을 쓰므로 기본은 숨김 */
        fun getShowJoystick(context: Context): Boolean {
            return this(context)[KEY_SHOW_JOYSTICK, false]
        }

        fun setShowJoystick(context: Context, value: Boolean) {
            this(context)[KEY_SHOW_JOYSTICK] = value
        }

        fun getRosbridgePort(context: Context): Int {
            return this(context)[KEY_ROSBRIDGE_PORT, RosBridgeClient.DEFAULT_PORT]
        }

        fun setRosbridgePort(context: Context, value: Int) {
            this(context)[KEY_ROSBRIDGE_PORT] = value
        }

        fun getCmdVelTopic(context: Context): String {
            return this(context)[KEY_CMD_VEL_TOPIC, RosBridgeClient.DEFAULT_TOPIC] ?: RosBridgeClient.DEFAULT_TOPIC
        }

        fun setCmdVelTopic(context: Context, value: String) {
            this(context)[KEY_CMD_VEL_TOPIC] = value
        }

        // 조이스틱 최대 속도 비율 (10~100%)
        fun getJoystickSpeed(context: Context): Int {
            return this(context)[KEY_JOYSTICK_SPEED, 30]
        }

        fun setJoystickSpeed(context: Context, value: Int) {
            this(context)[KEY_JOYSTICK_SPEED] = value
        }

        /** 앱을 열 때 GitHub 최신 릴리즈를 확인해 새 판이면 내려받아 설치할지 (update/AppUpdater). 기본은 끔 */
        fun getAutoUpdate(context: Context): Boolean {
            return this(context)[KEY_AUTO_UPDATE, false]
        }

        fun setAutoUpdate(context: Context, value: Boolean) {
            this(context)[KEY_AUTO_UPDATE] = value
        }
    }
}