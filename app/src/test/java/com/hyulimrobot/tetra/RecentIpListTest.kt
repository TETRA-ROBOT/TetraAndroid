package com.hyulimrobot.tetra

import org.junit.Assert.assertEquals
import org.junit.Test

class RecentIpListTest {
    private val a = "http://192.168.1.10:80"
    private val b = "http://192.168.1.20:80"
    private val c = "https://10.0.0.5:443"

    @Test
    fun newAddressGoesToTop() {
        assertEquals(listOf(c, a, b), RecentIpList.moveToFront(listOf(a, b), c))
    }

    @Test
    fun reconnectingMovesExistingAddressToTopWithoutDuplicate() {
        assertEquals(listOf(b, a, c), RecentIpList.moveToFront(listOf(a, b, c), b))
    }

    @Test
    fun removeKeepsOrderOfTheRest() {
        assertEquals(listOf(a, c), RecentIpList.remove(listOf(a, b, c), b))
    }

    @Test
    fun encodeDecodeRoundTripKeepsOrder() {
        val list = listOf(c, a, b)
        assertEquals(list, RecentIpList.decode(RecentIpList.encode(list)))
    }

    @Test
    fun decodeHandlesMissingAndBlankValues() {
        assertEquals(emptyList<String>(), RecentIpList.decode(null))
        assertEquals(emptyList<String>(), RecentIpList.decode(""))
        assertEquals(listOf(a, b), RecentIpList.decode("$a\n\n$b\n$a"))
    }

    @Test
    fun migratePutsLastConnectedFirstThenSorted() {
        // 글자 순: a(http://192.168.1.10) < b(http://192.168.1.20) < c(https://...)
        assertEquals(listOf(b, a, c), RecentIpList.migrate(setOf(c, a, b), b))
        assertEquals(listOf(a, b, c), RecentIpList.migrate(setOf(c, a, b), ""))
        assertEquals(listOf(a, b, c), RecentIpList.migrate(setOf(c, a, b), "http://1.1.1.1:80"))
    }
}
