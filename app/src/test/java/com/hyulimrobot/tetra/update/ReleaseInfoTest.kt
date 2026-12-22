package com.hyulimrobot.tetra.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseInfoTest {

    @Test
    fun versionCodeFollowsBuildGradleRule() {
        assertEquals(261101, ReleaseInfo.versionCodeOf("v26.11.1"))
        assertEquals(261222, ReleaseInfo.versionCodeOf("v26.12.22"))
        assertEquals(270101, ReleaseInfo.versionCodeOf("v27.01.1"))
    }

    @Test
    fun oldOrMalformedTagsAreRejected() {
        assertNull(ReleaseInfo.versionCodeOf("v1.1.8"))
        assertNull(ReleaseInfo.versionCodeOf("v26.13.1"))
        assertNull(ReleaseInfo.versionCodeOf("v26.11.01"))
        assertNull(ReleaseInfo.versionCodeOf("v26.11.100"))
        assertNull(ReleaseInfo.versionCodeOf("26.11.1"))
    }

    @Test
    fun latestRedirectGivesTagAndApkUrl() {
        val info = ReleaseInfo.fromLatestRedirect("https://github.com/TETRA-ROBOT/TetraAndroid/releases/tag/v26.12.2")!!
        assertEquals("v26.12.2", info.tag)
        assertEquals("26.12.2", info.versionName)
        assertEquals(261202, info.versionCode)
        assertEquals("https://github.com/TETRA-ROBOT/TetraAndroid/releases/download/v26.12.2/tetra-26.12.2.apk", info.apkUrl)
    }

    @Test
    fun redirectWithoutReleaseIsIgnored() {
        // 릴리즈가 하나도 없으면 GitHub 은 릴리즈 목록으로 보낸다
        assertNull(ReleaseInfo.fromLatestRedirect("https://github.com/TETRA-ROBOT/TetraAndroid/releases"))
        assertNull(ReleaseInfo.fromLatestRedirect("https://github.com/TETRA-ROBOT/TetraAndroid/releases/tag/v1.1.8"))
        assertNull(ReleaseInfo.fromLatestRedirect(null))
    }

    @Test
    fun onlyHigherVersionCodeIsNewer() {
        val info = ReleaseInfo.fromLatestRedirect("https://github.com/TETRA-ROBOT/TetraAndroid/releases/tag/v26.12.2")!!
        assertTrue(info.isNewerThan(261201))
        assertFalse(info.isNewerThan(261202)) // 같은 판 또는 그 태그 위의 개발판
        assertFalse(info.isNewerThan(270101))
        assertTrue(info.isNewerThan(16)) // 예전 1.1.7
    }
}
