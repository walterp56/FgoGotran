package com.fgogotran.storylibrary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryApiFallbackGuardTest {

    private var now = 1_000L
    private val guard = StoryApiFallbackGuard(clock = { now })

    @Test
    fun `three consecutive failures warn once and pause the fallback`() {
        assertNull(guard.onFallbackFailure(credentialFailure = false))
        assertNull(guard.onFallbackFailure(credentialFailure = false))
        assertEquals(StoryApiFallbackGuard.Warning.API_FAILURE, guard.onFallbackFailure(credentialFailure = false))
        assertFalse(guard.mayAttempt())
        // Still cooling down: a retry must not even ask.
        now += 30_000L
        assertFalse(guard.mayAttempt())
        now += 31_000L
        assertTrue(guard.mayAttempt())
        // A new failure after the cooldown pauses again but does not warn again.
        assertNull(guard.onFallbackFailure(credentialFailure = false))
        assertFalse(guard.mayAttempt())
    }

    @Test
    fun `a success resets the streak`() {
        guard.onFallbackFailure(credentialFailure = false)
        guard.onFallbackFailure(credentialFailure = false)
        guard.onFallbackSuccess()
        assertNull(guard.onFallbackFailure(credentialFailure = false))
        assertNull(guard.onFallbackFailure(credentialFailure = false))
        assertEquals(StoryApiFallbackGuard.Warning.API_FAILURE, guard.onFallbackFailure(credentialFailure = false))
    }

    @Test
    fun `a pack hit resets the streak`() {
        guard.onFallbackFailure(credentialFailure = false)
        guard.onFallbackFailure(credentialFailure = false)
        guard.onPackHit()
        assertNull(guard.onFallbackFailure(credentialFailure = false))
        assertNull(guard.onFallbackFailure(credentialFailure = false))
        assertEquals(StoryApiFallbackGuard.Warning.API_FAILURE, guard.onFallbackFailure(credentialFailure = false))
    }

    @Test
    fun `credentials warn immediately`() {
        assertEquals(
            StoryApiFallbackGuard.Warning.INVALID_CREDENTIALS,
            guard.onFallbackFailure(credentialFailure = true)
        )
        assertFalse(guard.mayAttempt())
    }

    @Test
    fun `unreadable text warns after three lines and never calls the api path`() {
        assertNull(guard.onUnreadableText())
        assertNull(guard.onUnreadableText())
        assertEquals(StoryApiFallbackGuard.Warning.UNREADABLE_TEXT, guard.onUnreadableText())
        assertNull(guard.onUnreadableText())
        // An unreadable line must not consume the API failure budget.
        assertNull(guard.onFallbackFailure(credentialFailure = false))
        assertTrue(guard.mayAttempt())
    }

    @Test
    fun `a scene change clears the cooldown and the streaks`() {
        guard.onFallbackFailure(credentialFailure = false)
        guard.onFallbackFailure(credentialFailure = false)
        guard.onFallbackFailure(credentialFailure = false)
        assertFalse(guard.mayAttempt())
        guard.onSceneChanged()
        assertTrue(guard.mayAttempt())
        assertNull(guard.onUnreadableText())
        assertNull(guard.onUnreadableText())
        assertEquals(StoryApiFallbackGuard.Warning.UNREADABLE_TEXT, guard.onUnreadableText())
    }

    @Test
    fun `a missing line without backup warns on every miss and records the first one`() {
        assertTrue(guard.onPackMissWithoutBackup())
        // Later misses keep warning; only the first one records a diagnostic event.
        assertFalse(guard.onPackMissWithoutBackup())
        assertFalse(guard.onPackMissWithoutBackup())
        // The hint must not pause the fallback or count as an API failure.
        assertTrue(guard.mayAttempt())
        assertNull(guard.onFallbackFailure(credentialFailure = false))
        guard.onSceneChanged()
        assertTrue(guard.onPackMissWithoutBackup())
    }

    @Test
    fun `a pack hit re-arms the no-backup hint`() {
        assertTrue(guard.onPackMissWithoutBackup())
        guard.onPackHit()
        assertTrue(guard.onPackMissWithoutBackup())
    }

    @Test
    fun `three consecutive misses switch to the unpacked warning and later misses keep it`() {
        assertFalse(guard.onPackMiss())
        assertFalse(guard.onPackMiss())
        assertTrue(guard.onPackMiss())
        assertTrue(guard.isUnpacked)
        // Every later miss keeps the warning on, without a second "entered" event.
        assertFalse(guard.onPackMiss())
        assertTrue(guard.isUnpacked)
        assertFalse(guard.onPackMiss())
        assertTrue(guard.isUnpacked)
    }

    @Test
    fun `the unpacked warning never pauses the api breaker`() {
        repeat(3) { guard.onPackMiss() }
        assertTrue(guard.mayAttempt())
    }

    @Test
    fun `a pack line clears the unpacked warning and the count starts over`() {
        repeat(3) { guard.onPackMiss() }
        assertTrue(guard.isUnpacked)
        guard.onPackHit()
        assertFalse(guard.isUnpacked)
        assertFalse(guard.onPackMiss())
        assertFalse(guard.onPackMiss())
        assertTrue(guard.onPackMiss())
        assertTrue(guard.isUnpacked)
    }

    @Test
    fun `a scene change clears the unpacked warning`() {
        repeat(3) { guard.onPackMiss() }
        assertTrue(guard.isUnpacked)
        guard.onSceneChanged()
        assertFalse(guard.isUnpacked)
    }
}
