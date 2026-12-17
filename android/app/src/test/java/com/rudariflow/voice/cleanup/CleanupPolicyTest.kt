package com.rudariflow.voice.cleanup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CleanupPolicyTest {
    @Test
    fun polishesANormalDictation() {
        assertNull(CleanupPolicy.skip(aiOn = true, modelReady = true, powerSave = false, words = 4))
    }

    @Test
    fun skipsInOrderOfCheapestReason() {
        assertEquals(CleanupPolicy.Skip.OFF, CleanupPolicy.skip(false, true, false, 40))
        assertEquals(CleanupPolicy.Skip.NO_MODEL, CleanupPolicy.skip(true, false, false, 40))
        assertEquals(CleanupPolicy.Skip.POWER_SAVE, CleanupPolicy.skip(true, true, true, 40))
        assertEquals(CleanupPolicy.Skip.SHORT, CleanupPolicy.skip(true, true, false, 3))
    }

    @Test
    fun timeLimitIsThePcRuleForTheCpu() {
        assertEquals(5_150L, CleanupPolicy.timeoutMs(1))
        assertEquals(11_000L, CleanupPolicy.timeoutMs(40))
        assertEquals(20_000L, CleanupPolicy.timeoutMs(500))
    }
}
