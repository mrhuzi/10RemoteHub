package org.remotehub.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.remotehub.android.core.AndroidActionSpec
import org.remotehub.android.core.AndroidGestureSlot
import org.remotehub.android.core.AndroidHoldPointPolicy
import org.remotehub.android.core.AndroidKeyAction

class HoldPointPolicyTest {

    @Test
    fun singlePhysicalHoldIsExclusiveWhileToggleHoldCoexistsWithOtherSlots() {
        val physicalSingle = AndroidActionSpec(
            action = AndroidKeyAction.HOLD_POINT,
            param = "0.50,0.93",
            paramLabel = "豆包九键空格",
            sendEnter = false,
        )
        assertTrue(AndroidHoldPointPolicy.isPhysicalSingleHold(physicalSingle))
        assertFalse(AndroidHoldPointPolicy.usesToggleHold(AndroidGestureSlot.SINGLE, physicalSingle))

        val toggleSingle = physicalSingle.copy(
            param = "0.90,0.50",
            paramLabel = "右边缘2倍速",
            sendEnter = true,
        )
        assertFalse(AndroidHoldPointPolicy.isPhysicalSingleHold(toggleSingle))
        assertTrue(AndroidHoldPointPolicy.usesToggleHold(AndroidGestureSlot.SINGLE, toggleSingle))
        assertEquals("按/停 右边缘2倍速", toggleSingle.summaryText())
        assertEquals("按住 豆包九键空格", physicalSingle.summaryText())
    }

    @Test
    fun doubleAndLongPressHoldPointAlwaysUseToggleHoldAndEdgePresetByDefault() {
        val dblDefault = AndroidHoldPointPolicy.defaultSpecForSlot(AndroidGestureSlot.DOUBLE)
        val longDefault = AndroidHoldPointPolicy.defaultSpecForSlot(AndroidGestureSlot.LONG_PRESS)
        assertEquals(AndroidKeyAction.HOLD_POINT, dblDefault.action)
        assertEquals("0.90,0.50", dblDefault.param)
        assertTrue(dblDefault.sendEnter)
        assertTrue(AndroidHoldPointPolicy.usesToggleHold(AndroidGestureSlot.DOUBLE, dblDefault))
        assertTrue(AndroidHoldPointPolicy.usesToggleHold(AndroidGestureSlot.LONG_PRESS, longDefault))

        // Even legacy/web-saved double or long-press HOLD_POINT with sendEnter=false resolves as toggle-hold.
        val legacyLong = AndroidActionSpec(
            action = AndroidKeyAction.HOLD_POINT,
            param = "0.10,0.50",
            sendEnter = false,
        )
        assertTrue(AndroidHoldPointPolicy.usesToggleHold(AndroidGestureSlot.DOUBLE, legacyLong))
        assertTrue(AndroidHoldPointPolicy.usesToggleHold(AndroidGestureSlot.LONG_PRESS, legacyLong))
    }

    @Test
    fun parseNormalizedPointClampsAndFallsBackSafely() {
        val (rx, ry) = AndroidHoldPointPolicy.parseNormalizedPoint("0.90, 0.50")
        assertEquals(0.90f, rx, 0.0001f)
        assertEquals(0.50f, ry, 0.0001f)

        val (cx, cy) = AndroidHoldPointPolicy.parseNormalizedPoint("1.50,-0.20")
        assertEquals(0.98f, cx, 0.0001f)
        assertEquals(0.02f, cy, 0.0001f)

        val (fx, fy) = AndroidHoldPointPolicy.parseNormalizedPoint("bad")
        assertEquals(0.90f, fx, 0.0001f)
        assertEquals(0.50f, fy, 0.0001f)
    }
}
