package com.hyulimrobot.tetra.link

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/** 블루투스로 등록한 로봇 */
data class LinkRobot(val name: String, val address: String)

/** 등록한 로봇 목록. 맨 앞이 마지막에 쓴 로봇이다 */
class LinkRobotStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("LINK_ROBOTS", Context.MODE_PRIVATE)

    fun load(): List<LinkRobot> = decode(prefs.getString(KEY, null))

    fun last(): LinkRobot? = load().firstOrNull()

    /** 등록하거나, 이미 있으면 맨 앞으로 옮긴다 */
    fun use(robot: LinkRobot) = save(listOf(robot) + load().filter { it.address != robot.address })

    fun remove(address: String) = save(load().filter { it.address != address })

    private fun save(robots: List<LinkRobot>) = prefs.edit { putString(KEY, encode(robots)) }

    companion object {
        private const val KEY = "robots"

        fun encode(robots: List<LinkRobot>): String =
            JSONArray(robots.map { JSONObject().put("name", it.name).put("address", it.address) }).toString()

        fun decode(text: String?): List<LinkRobot> = try {
            val array = JSONArray(text ?: "[]")
            (0 until array.length()).map { array.getJSONObject(it) }.map { LinkRobot(it.getString("name"), it.getString("address")) }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
