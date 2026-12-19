package com.nuvio.tv.streamgram

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class StreamGramSmokeTest {
    @Test fun packagedRuntimeStartsRestartsAndPreservesPrivateData() = runBlocking {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val context=instrumentation.targetContext
        val owner=Any()
        val sentinel=File(context.filesDir,"streamgram/smoke-sentinel")
        try {
            instrumentation.runOnMainSync {
                StreamGramHost.acquire(context,owner)
                StreamGramHost.setEnabled(true)
            }
            withTimeout(180000) {StreamGramHost.state.first {it.optString("phase")=="running"}}
            assertTrue(StreamGramHost.api("/setup/status","GET").getBoolean("embedded"))
            assertNull(StreamGramHost.manifest.value)
            sentinel.writeText("persistent")
            instrumentation.runOnMainSync {StreamGramHost.restart()}
            delay(2000)
            withTimeout(180000) {StreamGramHost.state.first {it.optString("phase")=="running"}}
            assertEquals("persistent",sentinel.readText())
        } finally {
            sentinel.delete()
            instrumentation.runOnMainSync {StreamGramHost.setEnabled(false);StreamGramHost.release(owner)}
        }
    }
}
