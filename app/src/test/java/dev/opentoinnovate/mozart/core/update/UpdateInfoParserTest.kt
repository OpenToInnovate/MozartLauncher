package dev.opentoinnovate.mozart.core.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateInfoParserTest {

    @Test
    fun parsesCompleteBuildInfoAndDetectsNewerVersionCode() {
        val json = """
            {
              "version": "0.1.0",
              "versionCode": 113,
              "buildNumber": 13,
              "commit": "abc1234",
              "builtAt": "2026-12-17T08:00:00Z",
              "apkFile": "MozartLauncher-v0.1.0-b13.apk",
              "apkBytes": 165000,
              "apkKb": 161,
              "apkSha256": "deadbeef0123456789",
              "releaseUrl": "https://github.com/OpenToInnovate/MozartLauncher/releases/download/v0.1.0-b13/MozartLauncher-v0.1.0-b13.apk",
              "signedRelease": true
            }
        """.trimIndent()

        val info = UpdateInfoParser.parse(json)
        assertNotNull(info)
        info!!
        assertEquals("0.1.0", info.version)
        assertEquals(113L, info.versionCode)
        assertEquals(13, info.buildNumber)
        assertEquals("abc1234", info.commit)
        assertEquals("MozartLauncher-v0.1.0-b13.apk", info.apkFile)
        assertEquals(161, info.apkKb)
        assertEquals("deadbeef0123456789", info.apkSha256)
        assertEquals(
            "https://github.com/OpenToInnovate/MozartLauncher/releases/download/v0.1.0-b13/MozartLauncher-v0.1.0-b13.apk",
            UpdateInfoParser.downloadUrl(info)
        )
        assertTrue(UpdateInfoParser.isNewer(info, 112L))
        assertFalse(UpdateInfoParser.isNewer(info, 113L))
    }

    @Test
    fun fallsBackToPagesApkUrlWhenReleaseUrlAbsent() {
        val json = """{"version":"0.1.0","versionCode":114,"buildNumber":14,"apkFile":"MozartLauncher-v0.1.0-b14.apk","apkBytes":163840}"""
        val info = UpdateInfoParser.parse(json)
        assertNotNull(info)
        info!!
        assertEquals(160, info.apkKb)
        assertEquals(
            "https://opentoinnovate.github.io/MozartLauncher/MozartLauncher-v0.1.0-b14.apk?v=114",
            UpdateInfoParser.downloadUrl(info)
        )
        assertNull(UpdateInfoParser.parse("""{"version":"0.1.0"}"""))
    }
}
