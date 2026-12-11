package org.remotehub.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.remotehub.android.core.AppUpdater
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

class AppUpdaterTest {
    @Test
    fun semverPrecedenceMatchesDesktopUpdater() {
        assertTrue(AppUpdater.isNewer("1.0.0-alpha.62", "1.0.0-rc.1"))
        assertTrue(AppUpdater.isNewer("1.0.0-rc.1", "1.0.0"))
        assertTrue(AppUpdater.isNewer("1.0.0-rc.1", "1.0.0-rc.2"))
        assertTrue(AppUpdater.isNewer("1.0.0-alpha.9", "1.0.0-alpha.10"))
        assertTrue(AppUpdater.isNewer("1.0.0", "1.0.1"))
        assertFalse(AppUpdater.isNewer("1.0.0", "1.0.0-rc.9"))
        assertFalse(AppUpdater.isNewer("1.0.0-rc.1", "1.0.0-rc.1"))
        assertFalse(AppUpdater.isNewer("1.0.0-rc.1", "v1.0.0-alpha.62"))
        assertEquals(0, AppUpdater.compareVersions("v1.0.0-rc.1", "1.0.0-rc.1"))
    }

    @Test
    fun sha256SumsPicksExactAssetLine() {
        val a = "a".repeat(64)
        val b = "B".repeat(64)
        val sums = "$a  10RemoteHub-1.0.0-rc.1-win-x64-Setup.exe\n$b *10RemoteHub-1.0.0-rc.1-android-arm64.apk\n"
        assertEquals("b".repeat(64), AppUpdater.parseSha256Sums(sums, "10RemoteHub-1.0.0-rc.1-android-arm64.apk"))
        assertNull(AppUpdater.parseSha256Sums(sums, "android-arm64.apk"))
    }

    @Test
    fun signatureMustMatchPublisherKey() {
        val gen = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val publisher = gen.generateKeyPair()
        val other = gen.generateKeyPair()
        val data = "sha256 list".toByteArray()
        val sig = Signature.getInstance("SHA256withRSA").run {
            initSign(publisher.private)
            update(data)
            sign()
        }
        val pem = "-----BEGIN PUBLIC KEY-----\n" +
            Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(publisher.public.encoded) +
            "\n-----END PUBLIC KEY-----"
        val key = AppUpdater.parsePublicKeyPem(pem)
        assertTrue(AppUpdater.verifySignature(data, sig, key))
        assertFalse(AppUpdater.verifySignature("tampered".toByteArray(), sig, key))
        assertFalse(AppUpdater.verifySignature(data, sig, other.public))
    }

    @Test
    fun githubDownloadsPreferOfficialSiteThenDirectThenMirrors() {
        val meta = "https://github.com/yizhixiaoheigou/10RemoteHub/releases/download/v1.0.0-rc.1/SHA256SUMS.txt"
        val metaSources = AppUpdater.downloadSources(meta)
        assertEquals(
            "${AppUpdater.OFFICIAL_SITE_DOWNLOAD_BASE}v1.0.0-rc.1/SHA256SUMS.txt",
            metaSources[0],
        )
        assertEquals(meta, metaSources[1])
        assertEquals(AppUpdater.DOWNLOAD_MIRRORS.map { it + meta }, metaSources.drop(2))

        val apk = "https://github.com/yizhixiaoheigou/10RemoteHub/releases/download/v1.0.1/10RemoteHub-1.0.1-android-arm64.apk"
        val apkSources = AppUpdater.downloadSources(apk)
        assertEquals(
            "${AppUpdater.OFFICIAL_SITE_DOWNLOAD_BASE}10RemoteHub-1.0.1-android-arm64.apk",
            apkSources[0],
        )
        assertEquals(apk, apkSources[1])

        // Non-official repo stays direct + mirrors only.
        val other = "https://github.com/other/repo/releases/download/v1.0.0/app.apk"
        assertNull(AppUpdater.officialSiteDownloadUrl(other))
        assertEquals(listOf(other) + AppUpdater.DOWNLOAD_MIRRORS.map { it + other }, AppUpdater.downloadSources(other))

        // Local test server stays direct only.
        assertEquals(listOf("http://127.0.0.1:8799/x.apk"), AppUpdater.downloadSources("http://127.0.0.1:8799/x.apk"))

        // Feed fallback uses official site latest.json only for default GitHub feed.
        assertEquals(
            listOf(AppUpdater.LATEST_URL, AppUpdater.OFFICIAL_SITE_LATEST_URL),
            AppUpdater.feedSources(AppUpdater.LATEST_URL),
        )
        assertEquals(
            listOf("http://127.0.0.1:8799/latest.json"),
            AppUpdater.feedSources("http://127.0.0.1:8799/latest.json"),
        )
    }

    @Test
    fun selectsMatchingApkFor64BitAnd32BitDevices() {
        val arm64 = "10RemoteHub-1.0.1-android-arm64.apk"
        val univ = "10RemoteHub-1.0.1-android-universal.apk"
        val armv7 = "10RemoteHub-1.0.1-android-armv7.apk"

        assertEquals(
            arm64,
            AppUpdater.selectBestApkAssetName(listOf(univ, armv7, arm64), listOf("arm64-v8a", "armeabi-v7a")),
        )
        assertEquals(
            univ,
            AppUpdater.selectBestApkAssetName(listOf(arm64, univ, armv7), listOf("armeabi-v7a")),
        )
        assertEquals(
            armv7,
            AppUpdater.selectBestApkAssetName(listOf(arm64, armv7), listOf("armeabi-v7a")),
        )
        assertNull(AppUpdater.selectBestApkAssetName(listOf(arm64), listOf("armeabi-v7a")))
    }

    @Test
    fun parsesSignedLatestJsonEntryForAndroid() {
        val sha = "C".repeat(64)
        val info = AppUpdater.buildReleaseFromLatestEntry(
            versionRaw = "v1.0.1",
            releaseUrlRaw = "https://10remotehub.craftworklab.com/",
            filenameRaw = "10RemoteHub-1.0.1-android-arm64.apk",
            url = "https://github.com/yizhixiaoheigou/10RemoteHub/releases/download/v1.0.1/10RemoteHub-1.0.1-android-arm64.apk",
            sha256Raw = sha,
            size = 3145728L,
        )
        assertEquals("1.0.1", info.version)
        assertEquals("10RemoteHub-1.0.1-android-arm64.apk", info.apkName)
        assertEquals("c".repeat(64), info.verifiedSha256)
        assertEquals(
            listOf("android-universal", "android-armv7", "android"),
            AppUpdater.preferredLatestJsonKeys(listOf("armeabi-v7a")),
        )
    }

    @Test
    fun rejectsHtmlSpaFallbackSoUpdaterFallsBackToNextMirror() {
        assertTrue(AppUpdater.isUnexpectedHtmlResponse("text/html; charset=utf-8"))
        assertTrue(AppUpdater.isUnexpectedHtmlResponse("APPLICATION/XHTML+XML"))
        assertFalse(AppUpdater.isUnexpectedHtmlResponse("application/octet-stream"))
        assertFalse(AppUpdater.isUnexpectedHtmlResponse("application/vnd.android.package-archive"))
        assertFalse(AppUpdater.isUnexpectedHtmlResponse("text/plain; charset=utf-8"))
        assertFalse(AppUpdater.isUnexpectedHtmlResponse(null))
    }
}

