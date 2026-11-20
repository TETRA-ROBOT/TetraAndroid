package com.hyulimrobot.tetra

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/** 저장된 접속 주소(이름 포함)를 SharedPreferences 에 읽고 쓴다. 순서·이름 규칙은 RecentIpList */
class SavedServerStore(private val context: Context) {

    private val prefs: SharedPreferences
        get() = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 최근에 접속한 주소가 맨 앞 */
    fun load(): List<SavedServer> {
        if (prefs.contains(KEY_SERVERS)) return RecentIpList.decode(prefs.getString(KEY_SERVERS, null))
        // 예전 판은 순서 없는 StringSet 에 주소만 두었다. 처음 한 번 옮기고 예전 값은 지운다
        val legacy = prefs.getStringSet(KEY_LEGACY_SET, emptySet()) ?: emptySet()
        val migrated = RecentIpList.migrate(legacy, PreferenceHelper.getServerIp(context))
        save(migrated)
        return migrated
    }

    fun addresses(): List<String> = load().map { it.address }

    /** 접속에 성공한 주소를 맨 앞으로. 처음 저장하면 defaultName(예: TETRA-M)으로 이름을 짓는다 */
    fun recordConnected(address: String, defaultName: String) {
        save(RecentIpList.moveToFront(load(), address, defaultName))
    }

    fun remove(address: String) {
        save(RecentIpList.remove(load(), address))
    }

    /** 이름·주소를 고친다. 새 주소가 다른 항목과 겹치면 false */
    fun update(oldAddress: String, newAddress: String, newName: String): Boolean {
        val updated = RecentIpList.update(load(), oldAddress, newAddress, newName) ?: return false
        save(updated)
        // 마지막 접속 주소를 고쳤으면 다음 실행 때 입력란에도 새 주소가 들어가게 맞춘다
        if (oldAddress != newAddress && PreferenceHelper.getServerIp(context) == oldAddress) {
            PreferenceHelper.setServerIp(context, newAddress)
        }
        return true
    }

    private fun save(servers: List<SavedServer>) {
        prefs.edit {
            putString(KEY_SERVERS, RecentIpList.encode(servers))
            // this = Editor (이 클래스의 remove(address) 와 헷갈리지 않게 적어 둔다)
            this.remove(KEY_LEGACY_SET)
        }
    }

    companion object {
        private const val PREFS_NAME = "SAVED_IPS"
        /** "주소<TAB>이름" 줄 목록. 이름이 생기기 전 판(주소만)도 같은 키라 그대로 읽힌다 */
        private const val KEY_SERVERS = "ip_list_recent"
        /** 맨 처음 판의 순서 없는 StringSet */
        private const val KEY_LEGACY_SET = "ip_list"
    }
}
