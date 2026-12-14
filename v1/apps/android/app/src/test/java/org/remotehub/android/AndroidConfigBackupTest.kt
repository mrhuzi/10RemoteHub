package org.remotehub.android

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.remotehub.android.core.AndroidActionSpec
import org.remotehub.android.core.AndroidAppLayer
import org.remotehub.android.core.AndroidBackupSnapshot
import org.remotehub.android.core.AndroidConfigBackup
import org.remotehub.android.core.AndroidKeyAction
import org.remotehub.android.core.AndroidKeyBinding
import org.remotehub.android.core.AndroidLayerOverride
import org.remotehub.android.core.AndroidRemoteProfile
import org.remotehub.android.core.BackupImportMode
import org.remotehub.android.core.BackupPhotoPayload

class AndroidConfigBackupTest {

    private fun sampleRemote(id: String, name: String): AndroidRemoteProfile {
        val b1 = AndroidKeyBinding(
            id = "b-up",
            keyCode = 19,
            scanCode = 103,
            trigger = "hid:7:82",
            keyName = "方向上",
            single = AndroidActionSpec(AndroidKeyAction.SCROLL_UP),
            doubleTap = AndroidActionSpec(AndroidKeyAction.DOUBLE_TAP_LIKE),
            longPress = AndroidActionSpec(AndroidKeyAction.HUD_TOGGLE),
            posX = 0.50f,
            posY = 0.28f,
        )
        val b2 = AndroidKeyBinding(
            id = "b-vendor",
            keyCode = 0,
            scanCode = 190,
            trigger = "scan:190",
            keyName = "专属键",
            single = AndroidActionSpec(
                action = AndroidKeyAction.LAUNCH_APP,
                param = "tv.danmaku.bili",
                paramLabel = "哔哩哔哩",
            ),
        )
        val layer = AndroidAppLayer(
            id = "layer-1",
            packageName = "com.ss.android.ugc.aweme",
            appName = "抖音",
            enabled = true,
            overrides = mapOf(
                "b-up" to AndroidLayerOverride(
                    single = AndroidActionSpec(AndroidKeyAction.SCROLL_DOWN),
                ),
            ),
        )
        return AndroidRemoteProfile(
            id = id,
            name = name,
            transport = "bluetooth",
            deviceName = "BT Remote",
            deviceAddress = "AA:BB:CC:DD:EE:FF",
            photoPath = "/fake/$id.jpg",
            bindings = listOf(b1, b2),
            appLayers = listOf(layer),
            appLayersEnabled = true,
        )
    }

    @Test
    fun roundTripPreservesBindingsLayersHotspotsAndEmbeddedPhotoWithoutSecrets() {
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x11, 0x22, 0x33, 0xFF.toByte(), 0xD9.toByte())
        val snapshot = AndroidBackupSnapshot(
            remotes = listOf(sampleRemote("r-1", "客厅遥控器")),
            activeRemoteId = "r-1",
            remappingEnabled = true,
            cursorSpeedLevel = 2,
            appVersion = "1.0.0",
            sourceDevice = "TestPhone",
            exportedAtMs = 1_733_800_000_000L,
        )

        val json = AndroidConfigBackup.encodeBackupJson(snapshot) { path ->
            if (path == "/fake/r-1.jpg") BackupPhotoPayload(fakeJpeg, "image/jpeg") else null
        }

        assertFalse("Backup must never contain API keys", json.contains("apiKey", ignoreCase = true))
        assertFalse("Backup must never contain pair token", json.contains("pair_token", ignoreCase = true))

        val parsed = AndroidConfigBackup.parseBackupJson(json).getOrThrow()
        assertEquals(AndroidConfigBackup.FORMAT_V1, parsed.format)
        assertEquals("TestPhone", parsed.sourceDevice)
        assertEquals(1, parsed.remotes.size)
        val r = parsed.remotes.first()
        assertEquals("客厅遥控器", r.profile.name)
        assertEquals(2, r.profile.bindings.size)
        assertEquals(0.50f, r.profile.bindings[0].posX!!, 0.001f)
        assertEquals(0.28f, r.profile.bindings[0].posY!!, 0.001f)
        assertEquals(190, r.profile.bindings[1].scanCode)
        assertEquals(AndroidKeyAction.LAUNCH_APP, r.profile.bindings[1].single.action)
        assertEquals("tv.danmaku.bili", r.profile.bindings[1].single.param)
        assertEquals(1, r.profile.appLayers.size)
        assertEquals(
            AndroidKeyAction.SCROLL_DOWN,
            r.profile.appLayers[0].overrides["b-up"]?.single?.action,
        )
        assertNotNull(r.photoBytes)
        assertArrayEquals(fakeJpeg, r.photoBytes)
    }

    @Test
    fun mergeModeUpdatesMatchingRemoteAndPreservesUnrelatedExistingRemotes() {
        val existingTvRemote = AndroidRemoteProfile(
            id = "tv-old",
            name = "电视自带遥控",
            bindings = emptyList(),
        )
        val existingSameId = AndroidRemoteProfile(
            id = "r-1",
            name = "客厅遥控器（旧版）",
            photoPath = "/local/old.jpg",
            bindings = emptyList(),
        )

        val fakeBytes = byteArrayOf(1, 2, 3, 4)
        val backupJson = AndroidConfigBackup.encodeBackupJson(
            AndroidBackupSnapshot(
                remotes = listOf(sampleRemote("r-1", "客厅遥控器"), sampleRemote("r-2", "卧室遥控器")),
                activeRemoteId = "r-2",
                remappingEnabled = true,
                cursorSpeedLevel = 2,
                sourceDevice = "MyPhone",
            ),
        ) { path ->
            if (path == "/fake/r-2.jpg") BackupPhotoPayload(fakeBytes, "image/png") else null
        }

        val parsed = AndroidConfigBackup.parseBackupJson(backupJson).getOrThrow()
        val written = mutableMapOf<String, ByteArray>()
        val applied = AndroidConfigBackup.applyBackup(
            existingRemotes = listOf(existingTvRemote, existingSameId),
            existingActiveId = "tv-old",
            existingRemappingEnabled = false,
            existingCursorSpeedLevel = 1,
            parsed = parsed,
            mode = BackupImportMode.MERGE,
            photoWriter = { id, bytes, mime ->
                written[id] = bytes
                "/restored/$id.${if (mime == "image/png") "png" else "jpg"}"
            },
        )

        assertEquals(3, applied.remotes.size)
        assertEquals(1, applied.updatedCount)
        assertEquals(1, applied.addedCount)
        assertEquals(1, applied.photosRestored)
        assertEquals("r-2", applied.activeRemoteId)
        assertEquals(2, applied.cursorSpeedLevel)
        assertTrue(applied.remappingEnabled)
        // r-1 had no photo in backup so existing local photo is preserved
        assertEquals("/local/old.jpg", applied.remotes.first { it.id == "r-1" }.photoPath)
        assertEquals(2, applied.remotes.first { it.id == "r-1" }.bindings.size)
        // r-2 got its embedded PNG restored
        assertEquals("/restored/r-2.png", applied.remotes.first { it.id == "r-2" }.photoPath)
        assertArrayEquals(fakeBytes, written["r-2"])
    }

    @Test
    fun replaceModeDropsPreviousRemotes() {
        val existing = listOf(AndroidRemoteProfile(id = "old-1", name = "旧遥控"))
        val backupJson = AndroidConfigBackup.encodeBackupJson(
            AndroidBackupSnapshot(
                remotes = listOf(sampleRemote("new-1", "新遥控")),
                activeRemoteId = "new-1",
                remappingEnabled = false,
                cursorSpeedLevel = 0,
            ),
        )
        val parsed = AndroidConfigBackup.parseBackupJson(backupJson).getOrThrow()
        val applied = AndroidConfigBackup.applyBackup(
            existingRemotes = existing,
            existingActiveId = "old-1",
            existingRemappingEnabled = true,
            existingCursorSpeedLevel = 1,
            parsed = parsed,
            mode = BackupImportMode.REPLACE,
        )
        assertEquals(1, applied.remotes.size)
        assertEquals("new-1", applied.remotes[0].id)
        assertEquals("new-1", applied.activeRemoteId)
        assertFalse(applied.remappingEnabled)
        assertEquals(0, applied.cursorSpeedLevel)
    }

    @Test
    fun rejectsMalformedOrWrongFormatBackup() {
        assertTrue(AndroidConfigBackup.parseBackupJson("").isFailure)
        assertTrue(AndroidConfigBackup.parseBackupJson("{not json}").isFailure)
        assertTrue(AndroidConfigBackup.parseBackupJson("""{"format":"other.v1","remotes":[]}""").isFailure)
        assertTrue(
            AndroidConfigBackup.parseBackupJson(
                """{"format":"${AndroidConfigBackup.FORMAT_V1}","remotes":[]}""",
            ).isFailure,
        )
    }

    @Test
    fun parsePushTargetAcceptsPairUriHttpUrlAndIpPort() {
        val fromPair = AndroidConfigBackup.parsePushTarget("squirrelremote://192.168.1.88:8765?token=aabbcc11").getOrThrow()
        assertEquals("192.168.1.88", fromPair.host)
        assertEquals(8765, fromPair.port)
        assertEquals("aabbcc11", fromPair.token)

        val fromHttp = AndroidConfigBackup.parsePushTarget("http://10.0.0.15:8766/?token=xyz999").getOrThrow()
        assertEquals("10.0.0.15", fromHttp.host)
        assertEquals(8766, fromHttp.port)
        assertEquals("xyz999", fromHttp.token)

        val fromIpOnly = AndroidConfigBackup.parsePushTarget("192.168.31.9", "tok123").getOrThrow()
        assertEquals("192.168.31.9", fromIpOnly.host)
        assertEquals(8765, fromIpOnly.port)
        assertEquals("tok123", fromIpOnly.token)

        assertTrue(AndroidConfigBackup.parsePushTarget("192.168.31.9", "").isFailure)
        assertTrue(AndroidConfigBackup.parsePushTarget("", "tok123").isFailure)
    }
}
