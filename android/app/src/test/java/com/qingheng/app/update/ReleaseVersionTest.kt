package com.qingheng.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseVersionTest {
    @Test fun versionsCompareRcAndStableCorrectly() {
        val old = ReleaseVersion.parse("v1.1.3")!!
        val rc5 = ReleaseVersion.parse("v1.2.0-rc.5")!!
        val rc6 = ReleaseVersion.parse("v1.2.0-rc.6")!!
        val rc7 = ReleaseVersion.parse("v1.2.0-rc.7")!!
        val rc8 = ReleaseVersion.parse("v1.2.0-rc.8")!!
        val rc9 = ReleaseVersion.parse("v1.2.0-rc.9")!!
        val rc10 = ReleaseVersion.parse("v1.2.0-rc.10")!!
        val rc11 = ReleaseVersion.parse("v1.2.0-rc.11")!!
        val rc12 = ReleaseVersion.parse("v1.2.0-rc.12")!!
        val rc13 = ReleaseVersion.parse("v1.2.0-rc.13")!!
        val rc14 = ReleaseVersion.parse("v1.2.0-rc.14")!!
        val stable120 = ReleaseVersion.parse("v1.2.0")!!
        val stable121 = ReleaseVersion.parse("v1.2.1")!!
        val stable122 = ReleaseVersion.parse("v1.2.2")!!
        val stable123 = ReleaseVersion.parse("v1.2.3")!!
        val stable124 = ReleaseVersion.parse("v1.2.4")!!
        val stable125 = ReleaseVersion.parse("v1.2.5")!!
        val stable130 = ReleaseVersion.parse("v1.3.0")!!
        val stable131 = ReleaseVersion.parse("v1.3.1")!!
        assertTrue(old < rc5)
        assertTrue(rc5 < rc6)
        assertTrue(rc6 < rc7)
        assertTrue(rc7 < rc8)
        assertTrue(rc8 < rc9)
        assertTrue(rc9 < rc10)
        assertTrue(rc10 < rc11)
        assertTrue(rc11 < rc12)
        assertTrue(rc12 < rc13)
        assertTrue(rc13 < rc14)
        assertTrue(rc14 < stable120)
        assertTrue(stable120 < stable121)
        assertTrue(stable121 < stable122)
        assertTrue(stable122 < stable123)
        assertTrue(stable123 < stable124)
        assertTrue(stable124 < stable125)
        assertTrue(stable125 < stable130)
        assertTrue(stable130 < stable131)
        assertNotNull(ReleaseVersion.parse(UpdateVersionPolicy.CURRENT_TAG))
        assertNull(ReleaseVersion.parse("v1.2.0-rc.test"))
        assertNull(ReleaseVersion.parse("v1.2.0-beta.8"))
        assertNull(ReleaseVersion.parse("https://other.example"))
    }

    @Test fun releaseNotesDeclareExactlyOneComponentScope() {
        val parser = UpdateComponentScope
        assertEquals(UpdateComponentScope.ANDROID_ONLY,
            parser.fromReleaseNotes("# Notes\n<!-- open-margin-components: android -->\n"))
        assertEquals(UpdateComponentScope.SERVER_ONLY,
            parser.fromReleaseNotes("<!-- open-margin-components: server -->"))
        assertEquals(UpdateComponentScope.BOTH,
            parser.fromReleaseNotes("<!-- open-margin-components: android,server -->\r\n## Changes"))
        assertEquals(UpdateComponentScope.UNSPECIFIED,
            parser.fromReleaseNotes("# Unmarked old release\nImproved server sync"))
        assertEquals(UpdateComponentScope.UNSPECIFIED,
            parser.fromReleaseNotes("<!-- open-margin-components: android, server -->"))
        assertEquals(UpdateComponentScope.UNSPECIFIED,
            parser.fromReleaseNotes("<!-- open-margin-components: android -->\n<!-- open-margin-components: server -->"))
    }

    @Test fun serverOnlyReleaseWithoutApkMustStillAppear() {
        val current = currentRelease()
        val releases = listOf(
            release(futureRc(1), true, false, UpdateComponentScope.SERVER_ONLY),
            release(futureRc(2), true, false, UpdateComponentScope.ANDROID_ONLY),
        )
        val latest = UpdateVersionPolicy.latestNewer(releases, current, true)
        assertEquals(futureRc(1), latest?.tag)
        assertEquals(UpdateComponentScope.SERVER_ONLY, latest?.componentScope)
        assertNull(UpdateVersionPolicy.latestNewer(releases, current, false))
    }

    @Test fun appOrBothReleaseRequiresSignedApkAndOldBuildCannotBeSuggested() {
        val current = currentRelease()
        val releases = listOf(
            release("v1.1.3", false),
            release("v1.2.0-rc.5", true),
            release(futureRc(1), true, false, UpdateComponentScope.BOTH),
            release(futureRc(2), true, true, UpdateComponentScope.BOTH),
        )
        assertEquals(futureRc(2),
            UpdateVersionPolicy.latestNewer(releases, current, true)?.tag)
        assertNull(UpdateVersionPolicy.latestNewer(releases, current, false))
        assertEquals(futureStable(),
            UpdateVersionPolicy.latestNewer(
                releases + release(futureStable(), false, true, UpdateComponentScope.ANDROID_ONLY),
                current, false
            )?.tag)
    }

    @Test fun legacyUnmarkedReleaseCanBeFoundButScopeMustStayUnknown() {
        val current = currentRelease()
        val candidate = release(futureRc(1), true, true)
        assertEquals(UpdateComponentScope.UNSPECIFIED,
            UpdateVersionPolicy.latestNewer(listOf(candidate), current, true)?.componentScope)
        assertNull(UpdateVersionPolicy.latestNewer(
            listOf(candidate.copy(hasSignedApk = false)), current, true))
    }

    @Test fun androidAndServerReleasesCombineIntoBothAcrossMultipleTags() {
        val current = currentRelease()
        val announcements = listOf(
            release(futureRc(1), true, true, UpdateComponentScope.ANDROID_ONLY),
            release(futureRc(2), true, false, UpdateComponentScope.SERVER_ONLY),
        )
        val result = UpdateVersionPolicy.latestNewer(announcements, current, true)
        assertEquals(futureRc(2), result?.tag)
        assertEquals(UpdateComponentScope.BOTH, result?.componentScope)
    }

    @Test fun unknownLegacyScopePreventsOverconfidentComponentAdvice() {
        val current = currentRelease()
        val announcements = listOf(
            release(futureRc(1), true, true, UpdateComponentScope.ANDROID_ONLY),
            release(futureRc(2), true, true, UpdateComponentScope.UNSPECIFIED),
        )
        assertEquals(UpdateComponentScope.UNSPECIFIED,
            UpdateVersionPolicy.latestNewer(announcements, current, true)?.componentScope)
    }

    @Test fun onlySignedApkNamesQualify() {
        assertTrue(UpdateVersionPolicy.isSignedApkName("open-margin-v1.2.0-signed.apk"))
        assertTrue(UpdateVersionPolicy.isSignedApkName("open-margin-v1.2.0-original-signature.apk"))
        assertFalse(UpdateVersionPolicy.isSignedApkName("app-release-unsigned.apk"))
        assertFalse(UpdateVersionPolicy.isSignedApkName("finance-server.zip"))
    }

    // 「比当前版本新」的样本必须随版本号走，不能写死。写死过一次（v1.49），
    // 版本号一提到 1.49.0 这批用例就集体失效，而且失效原因看起来像功能坏了。
    private fun currentRelease(): ReleaseVersion =
        ReleaseVersion.parse(UpdateVersionPolicy.CURRENT_TAG)!!

    private fun futureMinorTag(): String {
        val current = currentRelease()
        return "v${current.major}.${current.minor + 1}"
    }

    private fun futureRc(n: Int): String = "${futureMinorTag()}-rc.$n"

    private fun futureStable(): String = futureMinorTag()

    private fun release(
        tag: String,
        prerelease: Boolean,
        signed: Boolean = true,
        scope: UpdateComponentScope = UpdateComponentScope.UNSPECIFIED
    ) = PublishedRelease(tag, ReleaseVersion.parse(tag)!!, prerelease, signed, scope)
}
