package kr.co.codecraft.wheelchair

import android.content.Context
import android.content.SharedPreferences

class PreferenceHelper {
    companion object{
        private const val DEFAULT_PREF_NAME = "TETRA"

        private const val KEY_SERVER_IP = "serverIp"


        private inline fun SharedPreferences.edit(task: (SharedPreferences.Editor) -> Unit) {
            val editor = this.edit()
            task(editor)
            editor.apply()
        }

        operator fun SharedPreferences.set(key: String, value: Any?) {
            when (value) {
                is String? -> edit { it.putString(key, value) }
                is Int -> edit { it.putInt(key, value) }
                is Float -> edit { it.putFloat(key, value) }
                is Long -> edit { it.putLong(key, value) }
                is Boolean -> edit { it.putBoolean(key, value) }
                else -> throw UnsupportedOperationException("No implementation")
            }
        }

        @Suppress("UNCHECKED_CAST")
        operator fun <T> SharedPreferences.get(key: String, defaultValue: T? = null): T {
            return when (defaultValue) {
                is String -> getString(key, defaultValue as? String) as T
                is Int -> getInt(key, defaultValue as? Int ?: -1) as T
                is Boolean -> getBoolean(key, defaultValue as? Boolean ?: false) as T
                is Float -> getFloat(key, defaultValue as? Float ?: -1f) as T
                is Long -> getLong(key, defaultValue as? Long ?: -1) as T
                else -> throw UnsupportedOperationException("No implementation")
            }
        }

        private operator fun invoke(context: Context): SharedPreferences  =
            context.getSharedPreferences(DEFAULT_PREF_NAME, Context.MODE_PRIVATE)

        fun serverIp(context: Context): String{
            return this(context)[KEY_SERVER_IP, ""]
        }

        fun serverIp(context: Context, value: String){
            this(context)[KEY_SERVER_IP] = value
        }



    }

}