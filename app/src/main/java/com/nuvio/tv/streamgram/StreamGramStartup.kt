package com.nuvio.tv.streamgram

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The splash and playback have independent deadlines measured from the same launch. */
internal class StreamGramStartup {
    private val waiting = MutableStateFlow(false)
    val pending = waiting.asStateFlow()
    private val preparingSources = MutableStateFlow(false)
    val sourcesPending = preparingSources.asStateFlow()
    private var connected = false
    private var loaded = false
    private var started = false
    private var generation = 0

    // Only a real idle shutdown invalidates the prior server and its deadline.
    @Synchronized
    fun stoppedWhenIdle() {
        generation++
        started = false
        connected = false
        loaded = false
        finish()
    }

    @Synchronized
    fun begin(scope: CoroutineScope, elapsedMs: Long, waitForConnection: Boolean = true,
              hasSavedAccount: () -> Boolean = { true }) {
        if (started) return
        started = true
        val sourceBudget = 15_000L - elapsedMs
        if (sourceBudget <= 0) return
        val session = generation
        preparingSources.value = true
        val splashBudget = 10_000L - elapsedMs
        waiting.value = waitForConnection && splashBudget > 0
        if (waiting.value) scope.launch(start = CoroutineStart.UNDISPATCHED) {
            delay(splashBudget)
            synchronized(this@StreamGramStartup) {
                if (session == generation) waiting.value = false
            }
        }
        scope.launch {
            if (!hasSavedAccount()) finishSession(session)
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            delay(sourceBudget)
            finishSession(session)
        }
    }

    @Synchronized
    private fun finishSession(session: Int) {
        if (session == generation) finish()
    }

    @Synchronized
    fun serverReady(usable: Boolean, connecting: Boolean, connected: Boolean) {
        this.connected = connected
        if (!usable || (!connecting && !connected) || (connected && loaded)) finish()
    }

    @Synchronized
    fun addonLoaded(success: Boolean) {
        loaded = success
        if (!success || connected) finish()
    }

    fun finish() {
        preparingSources.value = false
        waiting.value = false
    }
}
