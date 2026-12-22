package com.nuvio.tv.streamgram

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Only the logo waits. The server and manifest fetch keep running after the deadline. */
internal class StreamGramStartup {
    private val waiting = MutableStateFlow(false)
    val pending = waiting.asStateFlow()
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
        if (!waitForConnection) return
        val remaining = 10_000L - elapsedMs
        if (remaining <= 0) return
        val session = generation
        waiting.value = true
        scope.launch {
            if (!hasSavedAccount()) finishSession(session)
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            delay(remaining)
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
        waiting.value = false
    }
}
