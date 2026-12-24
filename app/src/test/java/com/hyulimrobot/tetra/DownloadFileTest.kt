package com.hyulimrobot.tetra

import com.hyulimrobot.tetra.link.LinkRobot
import com.hyulimrobot.tetra.link.LinkRobotStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadFileTest {
    @Test
    fun `파일 이름에서 경로 문자를 없앤다`() {
        assertEquals("_a_녹화_1.mp4", DownloadFile.safeName("../a/녹화:1.mp4"))
        assertEquals("download", DownloadFile.safeName(" .. "))
        val long = DownloadFile.safeName("가".repeat(300) + ".csv")
        assertEquals(120, long.length)
        assertTrue(long.endsWith(".csv"))
    }

    @Test
    fun `등록한 로봇 목록을 그대로 되읽는다`() {
        val robots = listOf(LinkRobot("TETRA \"1\"", "AA:BB"), LinkRobot("로봇", "CC:DD"))
        assertEquals(robots, LinkRobotStore.decode(LinkRobotStore.encode(robots)))
        assertEquals(emptyList<LinkRobot>(), LinkRobotStore.decode("broken"))
        assertEquals(emptyList<LinkRobot>(), LinkRobotStore.decode(null))
    }
}
