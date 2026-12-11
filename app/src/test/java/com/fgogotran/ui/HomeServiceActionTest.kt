package com.fgogotran.ui

import com.fgogotran.accessibility.AccessibilityConnectionState
import com.fgogotran.ui.screen.HomeServiceAction
import com.fgogotran.ui.screen.homeServiceAction
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeServiceActionTest {
    @Test
    fun `overlay permission is requested first`() {
        for (accessibility in AccessibilityConnectionState.entries) {
            assertEquals(HomeServiceAction.ALLOW_OVERLAYS, homeServiceAction(false, false, accessibility))
        }
    }

    @Test
    fun `overlay permission exposes the next accessibility action`() {
        val cases = mapOf(
            AccessibilityConnectionState.DISABLED to HomeServiceAction.SET_UP_ACCESSIBILITY,
            AccessibilityConnectionState.ENABLED_NOT_CONNECTED to HomeServiceAction.CHECK_ACCESSIBILITY,
            AccessibilityConnectionState.UNKNOWN to HomeServiceAction.CHECK_ACCESSIBILITY,
            AccessibilityConnectionState.CONNECTED to HomeServiceAction.START
        )
        for ((accessibility, expectedAction) in cases) {
            assertEquals(expectedAction, homeServiceAction(false, true, accessibility))
        }
    }

    @Test
    fun `a running service can always be stopped`() {
        for (accessibility in AccessibilityConnectionState.entries) {
            assertEquals(HomeServiceAction.STOP, homeServiceAction(true, false, accessibility))
            assertEquals(HomeServiceAction.STOP, homeServiceAction(true, true, accessibility))
        }
    }
}
