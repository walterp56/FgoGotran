package com.fgogotran.ui

import com.fgogotran.accessibility.AccessibilityConnectionState
import com.fgogotran.ui.screen.HomeServiceAction
import com.fgogotran.ui.screen.HomeUiState
import com.fgogotran.ui.screen.homeServiceAction
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeServiceActionTest {
    private val home = HomeUiState(
        gameServer = "jp", targetLocale = "zh-Hant", storyChapterId = "",
        storyChapterVersion = null, storyChapterEnabled = false, activeChapter = null,
        apiReady = false, aiVoiceEnabled = false, serviceRunning = false, canDrawOverlays = true,
        accessibilityState = AccessibilityConnectionState.CONNECTED
    )

    @Test
    fun `translation setup is advisory and an applied chapter works without an API key`() {
        assertEquals(true, home.needsSource)
        assertEquals(HomeServiceAction.START, home.serviceAction)
        assertEquals(false, home.copy(apiReady = true).needsSource)
        assertEquals(true, home.copy(storyChapterEnabled = true).needsSource)
        val selected = home.copy(storyChapterId = "chapter")
        assertEquals(true, selected.needsSource)
        assertEquals(false, selected.copy(storyChapterEnabled = true).needsSource)
        for (server in listOf("cn", "tw", "en")) {
            assertEquals(false, home.copy(gameServer = server).needsSource)
        }
    }

    @Test
    fun `connection notice remains visible without disabling stop`() {
        val lost = home.copy(serviceRunning = true, accessibilityState = AccessibilityConnectionState.ENABLED_NOT_CONNECTED)
        assertEquals(HomeServiceAction.STOP, lost.serviceAction)
        assertEquals(HomeServiceAction.CHECK_ACCESSIBILITY.noticeRes, lost.permissionNotice)
        assertEquals(HomeServiceAction.ALLOW_OVERLAYS.noticeRes, lost.copy(canDrawOverlays = false).permissionNotice)
        assertEquals(null, home.permissionNotice)
    }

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
