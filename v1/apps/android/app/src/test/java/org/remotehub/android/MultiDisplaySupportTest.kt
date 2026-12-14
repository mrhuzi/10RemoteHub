package org.remotehub.android

import android.view.Display
import org.junit.Assert.assertEquals
import org.junit.Test
import org.remotehub.android.service.RemoteAccessibilityService

class MultiDisplaySupportTest {

    @Test
    fun focusedExternalDisplayTakesPriority() {
        val chosen = RemoteAccessibilityService.selectPreferredDisplayId(
            focusedDisplayId = 2,
            lastActiveDisplayId = Display.DEFAULT_DISPLAY,
            onlineDisplayIds = setOf(Display.DEFAULT_DISPLAY, 2),
            appWindowDisplayIds = listOf(Display.DEFAULT_DISPLAY, 2),
        )
        assertEquals(2, chosen)
    }

    @Test
    fun keepsLastExternalDisplayWhenFocusTransientlyMissing() {
        val chosen = RemoteAccessibilityService.selectPreferredDisplayId(
            focusedDisplayId = null,
            lastActiveDisplayId = 2,
            onlineDisplayIds = setOf(Display.DEFAULT_DISPLAY, 2),
            appWindowDisplayIds = listOf(Display.DEFAULT_DISPLAY, 2),
        )
        assertEquals(2, chosen)
    }

    @Test
    fun fallsBackToPhoneDisplayWhenExternalMonitorDisconnected() {
        val chosen = RemoteAccessibilityService.selectPreferredDisplayId(
            focusedDisplayId = 2,
            lastActiveDisplayId = 2,
            onlineDisplayIds = setOf(Display.DEFAULT_DISPLAY),
            appWindowDisplayIds = listOf(Display.DEFAULT_DISPLAY),
        )
        assertEquals(Display.DEFAULT_DISPLAY, chosen)
    }

    @Test
    fun picksExternalAppWindowWhenNoFocusYet() {
        val chosen = RemoteAccessibilityService.selectPreferredDisplayId(
            focusedDisplayId = null,
            lastActiveDisplayId = Display.DEFAULT_DISPLAY,
            onlineDisplayIds = setOf(Display.DEFAULT_DISPLAY, 3),
            appWindowDisplayIds = listOf(Display.DEFAULT_DISPLAY, 3),
        )
        assertEquals(3, chosen)
    }

    @Test
    fun switchesBackToPhoneWhenPhoneWindowActivelyFocused() {
        val chosen = RemoteAccessibilityService.selectPreferredDisplayId(
            focusedDisplayId = Display.DEFAULT_DISPLAY,
            lastActiveDisplayId = 2,
            onlineDisplayIds = setOf(Display.DEFAULT_DISPLAY, 2),
            appWindowDisplayIds = listOf(Display.DEFAULT_DISPLAY, 2),
        )
        assertEquals(Display.DEFAULT_DISPLAY, chosen)
    }
}
