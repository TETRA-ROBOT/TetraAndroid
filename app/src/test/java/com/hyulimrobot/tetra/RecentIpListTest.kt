package com.hyulimrobot.tetra

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentIpListTest {
    private val a = "http://192.168.1.10:80"
    private val b = "http://192.168.1.20:80"
    private val c = "https://10.0.0.5:443"

    @Test
    fun newAddressGoesToTopWithDefaultName() {
        val list = listOf(SavedServer(a, "TETRA-M"))
        assertEquals(listOf(SavedServer(b, "TETRA-H"), SavedServer(a, "TETRA-M")), RecentIpList.moveToFront(list, b, "TETRA-H"))
    }

    @Test
    fun duplicateDefaultNamesGetNumbered() {
        var list = RecentIpList.moveToFront(emptyList(), a, "TETRA-M")
        list = RecentIpList.moveToFront(list, b, "TETRA-M")
        list = RecentIpList.moveToFront(list, c, "TETRA-M")
        assertEquals(listOf("TETRA-M 2", "TETRA-M 1", "TETRA-M"), list.map { it.name })
    }

    @Test
    fun reconnectingKeepsEditedNameAndMovesToTop() {
        val list = listOf(SavedServer(a, "1층 로봇"), SavedServer(b, "창고"))
        assertEquals(listOf(SavedServer(b, "창고"), SavedServer(a, "1층 로봇")), RecentIpList.moveToFront(list, b, "TETRA-M"))
    }

    @Test
    fun removeKeepsOrderOfTheRest() {
        val list = listOf(SavedServer(a, "x"), SavedServer(b, "y"), SavedServer(c, "z"))
        assertEquals(listOf(SavedServer(a, "x"), SavedServer(c, "z")), RecentIpList.remove(list, b))
    }

    @Test
    fun updateKeepsPositionAndRejectsDuplicateAddress() {
        val list = listOf(SavedServer(a, "x"), SavedServer(b, "y"))
        assertEquals(
            listOf(SavedServer(a, "x"), SavedServer("http://192.168.1.30:8080", "새 이름")),
            RecentIpList.update(list, b, "http://192.168.1.30:8080", "  새 이름 "),
        )
        assertNull(RecentIpList.update(list, b, a, "y"))
        assertEquals(listOf(SavedServer(a, "x"), SavedServer(b, "z")), RecentIpList.update(list, b, b, "z"))
    }

    @Test
    fun encodeDecodeRoundTripKeepsOrderAndNames() {
        val list = listOf(SavedServer(c, "TETRA-MH"), SavedServer(a, ""), SavedServer(b, "탭\t이 들어간\n이름"))
        val decoded = RecentIpList.decode(RecentIpList.encode(list))
        assertEquals(listOf(c, a, b), decoded.map { it.address })
        assertEquals(listOf("TETRA-MH", "", "탭 이 들어간 이름"), decoded.map { it.name })
    }

    @Test
    fun decodeReadsAddressOnlyLinesFromPreviousVersion() {
        assertEquals(emptyList<SavedServer>(), RecentIpList.decode(null))
        assertEquals(listOf(SavedServer(a, ""), SavedServer(b, "")), RecentIpList.decode("$a\n\n$b\n$a"))
    }

    @Test
    fun migratePutsLastConnectedFirstThenSorted() {
        assertEquals(listOf(b, a, c), RecentIpList.migrate(setOf(c, a, b), b).map { it.address })
        assertEquals(listOf(a, b, c), RecentIpList.migrate(setOf(c, a, b), "").map { it.address })
    }

    @Test
    fun nameIsCleanedAndLimited() {
        assertEquals("a b", RecentIpList.cleanName(" a\t\nb "))
        assertEquals(RecentIpList.MAX_NAME_LENGTH, RecentIpList.cleanName("x".repeat(100)).length)
    }

    @Test
    fun modelDisplayName() {
        assertEquals("TETRA-MH", RecentIpList.modelDisplayName("mh"))
        assertNull(RecentIpList.modelDisplayName(" "))
        assertNull(RecentIpList.modelDisplayName(null))
    }

    @Test
    fun parseAddress() {
        assertEquals(ServerAddress("http", "192.168.1.10", 80), RecentIpList.parseAddress(a))
        assertEquals(ServerAddress("https", "10.0.0.5", 443), RecentIpList.parseAddress("https://10.0.0.5"))
        assertEquals(ServerAddress("http", "10.0.0.5", 8080), RecentIpList.parseAddress("10.0.0.5:8080"))
        assertNull(RecentIpList.parseAddress("ftp://10.0.0.5:21"))
        assertNull(RecentIpList.parseAddress("http://10.0.0.256:80"))
        assertNull(RecentIpList.parseAddress("http://10.0.0.5:70000"))
        assertEquals("http://192.168.1.10:80", ServerAddress("http", "192.168.1.10", 80).toString())
    }

    @Test
    fun ipv4Validation() {
        assertTrue(RecentIpList.isValidIpv4("0.0.0.0"))
        assertFalse(RecentIpList.isValidIpv4("1.2.3"))
        assertFalse(RecentIpList.isValidIpv4("1.2.3.a"))
        assertFalse(RecentIpList.isValidIpv4("1..3.4"))
    }
}
