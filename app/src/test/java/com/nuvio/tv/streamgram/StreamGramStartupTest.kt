package com.nuvio.tv.streamgram

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StreamGramStartupTest {
    @Test fun disabledWaitNeverBlocksOrRearmsOnLateConnection() = runTest {
        val gate = StreamGramStartup()
        gate.begin(this, 0, waitForConnection = false)
        assertFalse(gate.pending.value)
        gate.begin(this, 1, waitForConnection = true)
        gate.serverReady(usable = true, connecting = true, connected = false)
        assertFalse(gate.pending.value)
        gate.addonLoaded(true)
        gate.serverReady(true, false, true)
        assertFalse(gate.pending.value)
    }

    @Test fun playbackWaitsForLateAddonEvenWithSplashDisabled() = runTest {
        val gate = StreamGramStartup()
        gate.begin(this, 0, waitForConnection = false)
        assertFalse(gate.pending.value)
        advanceTimeBy(9000)
        gate.serverReady(true, false, true)
        assertTrue(gate.sourcesPending.value)
        gate.addonLoaded(true)
        assertFalse(gate.sourcesPending.value)
    }

    @Test fun playbackHasOneBoundedBudgetAcrossRequests() = runTest {
        val gate = StreamGramStartup()
        gate.begin(this, 3000)
        advanceTimeBy(7001)
        assertFalse(gate.pending.value)
        assertTrue(gate.sourcesPending.value)
        gate.begin(this, 0)
        advanceTimeBy(5000)
        assertFalse(gate.sourcesPending.value)
    }

    @Test fun deadlineIncludesAppStartupAndCannotRearm() = runTest {
        val gate = StreamGramStartup()
        gate.begin(this, 3000)
        advanceTimeBy(6999)
        assertTrue(gate.pending.value)
        advanceTimeBy(1)
        runCurrent()
        assertFalse(gate.pending.value)
        gate.begin(this, 0)
        assertFalse(gate.pending.value)
    }

    @Test fun idleRestartNeedsFreshSignalsAndIgnoresOldDeadline() = runTest {
        val gate = StreamGramStartup()
        gate.begin(this, 0)
        gate.serverReady(true, false, true)
        gate.addonLoaded(true)
        advanceTimeBy(4000)
        gate.stoppedWhenIdle()
        gate.begin(this, 0)
        gate.serverReady(true, false, true)
        advanceTimeBy(6001)
        assertTrue(gate.pending.value)
        gate.addonLoaded(true)
        assertFalse(gate.pending.value)
    }

    @Test fun idleRestartRespectsMissingAccountAndOptOut() = runTest {
        val gate = StreamGramStartup()
        gate.begin(this, 0)
        gate.stoppedWhenIdle()
        gate.begin(this, 0, hasSavedAccount = { false })
        runCurrent()
        assertFalse(gate.pending.value)
        gate.stoppedWhenIdle()
        gate.begin(this, 0, waitForConnection = false)
        assertFalse(gate.pending.value)
    }

    @Test fun waitsForBothSignalsInEitherOrder() = runTest {
        for (addonFirst in listOf(true, false)) {
            val gate = StreamGramStartup()
            gate.begin(this, 0)
            gate.serverReady(usable = true, connecting = true, connected = false)
            if (addonFirst) gate.addonLoaded(true) else gate.serverReady(true, false, true)
            assertTrue(gate.pending.value)
            if (addonFirst) gate.serverReady(true, false, true) else gate.addonLoaded(true)
            assertFalse(gate.pending.value)
        }
    }

    @Test fun missingAccountOrFailureDoesNotWait() = runTest {
        for (fail in listOf<(StreamGramStartup) -> Unit>(
            { it.serverReady(false, false, false) },
            { it.serverReady(true, false, false) },
            { it.addonLoaded(false) },
            { it.finish() },
        )) {
            val gate = StreamGramStartup()
            gate.begin(this, 0)
            fail(gate)
            assertFalse(gate.sourcesPending.value)
            assertFalse(gate.pending.value)
        }
    }
}
