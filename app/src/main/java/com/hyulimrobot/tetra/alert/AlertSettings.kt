package com.hyulimrobot.tetra.alert

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 알림을 받을 서버 하나 */
data class AlertTarget(
    val id: String,
    val name: String,
    /** http(s)://ip:port (웹뷰로 여는 주소와 같다) */
    val address: String,
    val kind: AlertServerKind,
    /** 멀티관제 로그인 아이디 (싱글관제는 비움) */
    val username: String = "",
    /** 멀티관제 비밀번호를 [SecretBox] 로 암호화한 값 */
    val encryptedPassword: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("address", address)
        .put("kind", kind.name)
        .put("username", username)
        .put("password", encryptedPassword)

    companion object {
        fun fromJson(o: JSONObject): AlertTarget? {
            val kind = runCatching { AlertServerKind.valueOf(o.optString("kind")) }.getOrNull() ?: return null
            val address = o.optString("address").ifEmpty { return null }
            return AlertTarget(
                id = o.optString("id").ifEmpty { UUID.randomUUID().toString() },
                name = o.optString("name").ifEmpty { address },
                address = address,
                kind = kind,
                username = o.optString("username"),
                encryptedPassword = o.optString("password"),
            )
        }
    }
}

/** 알림 받기 설정 (켜기 · 최소 단계 · 대상 목록) */
class AlertSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_ENABLED, value) }

    /** 이 단계 이상만 휴대폰에 띄운다. 기본은 주의(WARNING) */
    var minSeverity: AlertSeverity
        get() = runCatching { AlertSeverity.valueOf(prefs.getString(KEY_MIN_SEVERITY, null) ?: "") }.getOrDefault(AlertSeverity.WARNING)
        set(value) = prefs.edit { putString(KEY_MIN_SEVERITY, value.name) }

    fun targets(): List<AlertTarget> {
        val raw = prefs.getString(KEY_TARGETS, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(AlertTarget::fromJson) }
    }

    fun saveTargets(list: List<AlertTarget>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit { putString(KEY_TARGETS, arr.toString()) }
    }

    /** 같은 주소가 있으면 바꾸고, 없으면 끝에 더한다 */
    fun upsert(target: AlertTarget) {
        val list = targets().toMutableList()
        val i = list.indexOfFirst { it.id == target.id || it.address == target.address }
        if (i >= 0) list[i] = target.copy(id = list[i].id) else list += target
        saveTargets(list)
    }

    fun remove(id: String) {
        saveTargets(targets().filterNot { it.id == id })
        prefs.edit { remove(KEY_LAST_FLEET_ID + id) }
    }

    /** 멀티관제에서 마지막으로 본 알림 번호 (다시 붙었을 때 놓친 알림만 띄우려고) */
    fun lastFleetAlertId(targetId: String): Long = prefs.getLong(KEY_LAST_FLEET_ID + targetId, -1L)

    fun setLastFleetAlertId(targetId: String, id: Long) = prefs.edit { putLong(KEY_LAST_FLEET_ID + targetId, id) }

    companion object {
        private const val PREF_NAME = "TETRA_ALERTS"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_MIN_SEVERITY = "minSeverity"
        private const val KEY_TARGETS = "targets"
        private const val KEY_LAST_FLEET_ID = "lastFleetAlertId."
    }
}

/**
 * 비밀번호를 안드로이드 키 저장소(AES-GCM) 키로 암호화한다. 키는 기기 밖으로 나가지 않으므로
 * 백업·다른 기기로 옮긴 설정에서는 풀리지 않는다 (그때는 비밀번호를 다시 넣는다).
 */
object SecretBox {
    private const val KEY_ALIAS = "tetra_alert_secret"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val out = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    /** 풀 수 없으면 null */
    fun decrypt(encoded: String): String? = runCatching {
        val all = Base64.decode(encoded, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all, 0, 12))
        String(cipher.doFinal(all, 12, all.size - 12), Charsets.UTF_8)
    }.getOrNull()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }
}
