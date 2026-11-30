package secretspace.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The update check reads versions as the PC's update_check does, from the list of releases. */
class UpdateCheckTest {
    @Test fun versionsCompareAsOnThePc() {
        assertEquals(listOf(4, 2, 0, 3, 0), UpdateCheck.versionKey("v4.2.0"))
        assertEquals(listOf(4, 2, 0, 2, 1), UpdateCheck.versionKey("4.2.0-rc.1"))
        assertNull(UpdateCheck.versionKey("4.2"))
        assertNull(UpdateCheck.versionKey("latest"))
        assertTrue(UpdateCheck.isNewer("v0.10.0", "0.9.0"), "10 is more than 9, not less as text")
        assertTrue(UpdateCheck.isNewer("1.0.0", "1.0.0-rc.2"))
        assertFalse(UpdateCheck.isNewer("0.9.0", "0.9.0"))
        assertFalse(UpdateCheck.isNewer("nonsense", "0.9.0"))
    }

    @Test fun theNewestReleaseIsPickedDraftsLeftOut() {
        val answer = """[
            {"tag_name": "v0.9.0", "draft": false, "prerelease": true, "html_url": "https://github.com/x/y/releases/tag/v0.9.0"},
            {"tag_name": "v0.11.0", "draft": true, "html_url": "https://github.com/x/y/releases/tag/v0.11.0"},
            {"tag_name": "v0.10.0", "draft": false, "prerelease": true, "html_url": "https://evil.example/v0.10.0"},
            {"tag_name": "not-a-version", "draft": false},
            "garbage"
        ]"""
        val r = UpdateCheck.newest(answer)!!
        assertEquals("0.10.0", r.version)
        assertEquals(UpdateCheck.PAGE, r.page, "only a github.com page is opened")
        assertNull(r.download, "no APK among its files: only the page")
        assertNull(UpdateCheck.newest("[]"))
        assertFailsWith<java.io.IOException> { UpdateCheck.newest("""{"message": "rate limited"}""") }
    }

    /** 1.0.0 is a normal release ("Latest"); every 0.x before it was a pre-release. */
    @Test fun theFirstStableReleaseFollowsThePreReleases() {
        assertTrue(UpdateCheck.isNewer("v1.0.0", "0.13.3"), "1 is more than 0.13, by number")
        assertFalse(UpdateCheck.isNewer("v0.13.3", "1.0.0"))
        assertFalse(UpdateCheck.isNewer("v0.99.99", "1.0.0"))
        val answer = """[
            {"tag_name": "v1.0.0", "draft": false, "prerelease": false, "html_url": "https://github.com/x/y/releases/tag/v1.0.0"},
            {"tag_name": "v0.13.3", "draft": false, "prerelease": true, "html_url": "https://github.com/x/y/releases/tag/v0.13.3"},
            {"tag_name": "v0.13.2", "draft": false, "prerelease": true, "html_url": "https://github.com/x/y/releases/tag/v0.13.2"}
        ]"""
        val r = UpdateCheck.newest(answer)!!
        assertEquals("1.0.0", r.version, "the normal release counts like the pre-releases")
        assertTrue(UpdateCheck.isNewer(r.version, "0.13.3"), "a 0.13.3 phone is offered 1.0.0")
        assertFalse(UpdateCheck.isNewer(r.version, "1.0.0"), "a 1.0.0 phone is offered nothing")
    }

    /** Owner 2026-11-29: the button downloads the APK, not the page (which showed the source code). */
    @Test fun theApkOfTheNewestReleaseIsDownloaded() {
        val own = UpdateCheck.DOWNLOADS + "v0.14.0/SecretSpace-Android-0.14.0.apk"
        fun release(vararg urls: String) = """[{"tag_name": "v0.14.0", "draft": false, "prerelease": true,
            "html_url": "https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v0.14.0",
            "assets": [""" + urls.joinToString(",") { """{"browser_download_url": "$it"}""" } + "]}]"
        assertEquals(own, UpdateCheck.newest(release(UpdateCheck.DOWNLOADS + "v0.14.0/x.apk.sha256", own))!!.download)
        for (bad in listOf("https://evil.example/SecretSpace-Android-0.14.0.apk",
                "https://github.com/someone/else/releases/download/v0.14.0/SecretSpace-Android-0.14.0.apk",
                UpdateCheck.DOWNLOADS + "v0.14.0/x.apk.sha256",
                UpdateCheck.DOWNLOADS + "../../../someone/else/x.apk",
                UpdateCheck.DOWNLOADS + "v0.14.0/x.exe?.apk")) {
            val r = UpdateCheck.newest(release(bad))!!
            assertNull(r.download, bad)
            assertEquals("https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v0.14.0", r.page)
        }
    }
}
