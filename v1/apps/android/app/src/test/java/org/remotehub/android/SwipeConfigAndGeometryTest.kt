package org.remotehub.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.remotehub.android.core.AndroidActionSpec
import org.remotehub.android.core.AndroidKeyAction
import org.remotehub.android.core.AndroidSwipeConfig
import org.remotehub.android.core.AndroidSwipeGeometry

class SwipeConfigAndGeometryTest {

    @Test
    fun emptyParamUsesActionDefaultsAndEncodesBackToEmpty() {
        val vCfg = AndroidSwipeConfig.parse(AndroidKeyAction.SCROLL_DOWN, "")
        assertEquals(AndroidSwipeConfig.DEFAULT_VERTICAL_PERCENT, vCfg.distancePercent)
        assertFalse(vCfg.noInertia)
        assertFalse(vCfg.isCustom(AndroidKeyAction.SCROLL_DOWN))
        assertEquals("", vCfg.encode(AndroidKeyAction.SCROLL_DOWN))

        val hCfg = AndroidSwipeConfig.parse(AndroidKeyAction.SWIPE_LEFT, "")
        assertEquals(AndroidSwipeConfig.DEFAULT_HORIZONTAL_PERCENT, hCfg.distancePercent)
        assertFalse(hCfg.noInertia)
        assertFalse(hCfg.isCustom(AndroidKeyAction.SWIPE_LEFT))
        assertEquals("", hCfg.encode(AndroidKeyAction.SWIPE_LEFT))
    }

    @Test
    fun customPercentAndSteadyModeRoundtripAndClamp() {
        val steady = AndroidSwipeConfig(distancePercent = 50, noInertia = true)
        val encoded = steady.encode(AndroidKeyAction.SCROLL_DOWN)
        assertEquals("50,steady", encoded)
        assertEquals(steady, AndroidSwipeConfig.parse(AndroidKeyAction.SCROLL_DOWN, encoded))
        assertTrue(steady.isCustom(AndroidKeyAction.SCROLL_DOWN))

        val defaultDistSteady = AndroidSwipeConfig(
            distancePercent = AndroidSwipeConfig.DEFAULT_VERTICAL_PERCENT,
            noInertia = true,
        )
        assertEquals("44,steady", defaultDistSteady.encode(AndroidKeyAction.SCROLL_UP))
        assertTrue(defaultDistSteady.isCustom(AndroidKeyAction.SCROLL_UP))

        val tooSmall = AndroidSwipeConfig.parse(AndroidKeyAction.SCROLL_DOWN, "3,steady")
        assertEquals(AndroidSwipeConfig.MIN_PERCENT, tooSmall.distancePercent)
        assertTrue(tooSmall.noInertia)

        val tooLarge = AndroidSwipeConfig.parse(AndroidKeyAction.SWIPE_RIGHT, "99%")
        assertEquals(AndroidSwipeConfig.MAX_PERCENT, tooLarge.distancePercent)
        assertFalse(tooLarge.noInertia)
    }

    @Test
    fun verticalTrackStaysInsideCommentSheetsAndAvoidsSystemBars() {
        val h = 2400
        // 35% swipe (typical Douyin comment half-screen drag) stays safely inside Y=0.32..0.88.
        val down35 = AndroidSwipeGeometry.verticalTrack(h, 35, up = false)
        assertTrue("SCROLL_DOWN drags upward (startY > endY)", down35.startPx > down35.endPx)
        assertEquals(h * 0.35f, down35.startPx - down35.endPx, 2f)
        assertTrue("endY avoids comment top edge", down35.endPx >= h * 0.35f)
        assertTrue("startY avoids bottom gesture bar", down35.startPx <= h * 0.88f)

        // SCROLL_UP reverses start/end identically.
        val up35 = AndroidSwipeGeometry.verticalTrack(h, 35, up = true)
        assertEquals(down35.endPx, up35.startPx, 0.01f)
        assertEquals(down35.startPx, up35.endPx, 0.01f)

        // Maximum 75% swipe stays within safe vertical bounds [0.14, 0.88].
        val down75 = AndroidSwipeGeometry.verticalTrack(h, 75, up = false)
        assertTrue(down75.endPx >= h * 0.14f - 0.5f)
        assertTrue(down75.startPx <= h * 0.88f + 0.5f)
    }

    @Test
    fun horizontalTrackAvoidsBackGestureEdgesAndMatchesLegacyDefault() {
        val w = 1080
        val left60 = AndroidSwipeGeometry.horizontalTrack(w, 60, toLeft = true)
        assertEquals(w * 0.80f, left60.startPx, 1f)
        assertEquals(w * 0.20f, left60.endPx, 1f)

        val right75 = AndroidSwipeGeometry.horizontalTrack(w, 75, toLeft = false)
        assertTrue("startX stays inside edge-back margin", right75.startPx >= w * 0.12f - 0.5f)
        assertTrue("endX stays inside edge-back margin", right75.endPx <= w * 0.88f + 0.5f)
        assertEquals(w * 0.75f, right75.endPx - right75.startPx, 2f)
    }

    @Test
    fun timingDistinguishesFastFlingApi26SteadyAndApi24Steady() {
        val fast = AndroidSwipeGeometry.timing(distancePercent = 45, noInertia = false, apiLevel = 35)
        assertEquals(AndroidSwipeGeometry.FAST_SWIPE_DURATION_MS, fast.moveDurationMs)
        assertEquals(0L, fast.settleDurationMs)

        val steadyModern = AndroidSwipeGeometry.timing(distancePercent = 50, noInertia = true, apiLevel = 26)
        assertTrue(steadyModern.moveDurationMs in 260L..380L)
        assertEquals(AndroidSwipeGeometry.STEADY_SETTLE_DURATION_MS, steadyModern.settleDurationMs)

        val steadyLegacy = AndroidSwipeGeometry.timing(distancePercent = 50, noInertia = true, apiLevel = 24)
        assertTrue("API 24 slows drag to reduce fling", steadyLegacy.moveDurationMs >= 480L)
        assertEquals(0L, steadyLegacy.settleDurationMs)
    }

    @Test
    fun actionSummaryReflectsCustomPercentAndSteadyMode() {
        val defaultSpec = AndroidActionSpec(action = AndroidKeyAction.SCROLL_DOWN)
        assertEquals(AndroidKeyAction.SCROLL_DOWN.label, defaultSpec.summaryText())

        val customSteady = AndroidActionSpec(action = AndroidKeyAction.SCROLL_DOWN, param = "45,steady")
        assertEquals("下滑 45%（稳滑）", customSteady.summaryText())

        val customFast = AndroidActionSpec(action = AndroidKeyAction.SWIPE_LEFT, param = "30")
        assertEquals("左滑 30%", customFast.summaryText())
    }
}
