package com.nuvio.tv.streamgram

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import android.content.Intent
import android.graphics.Bitmap

@RunWith(AndroidJUnit4::class)
class StreamGramSmokeTest {
    @Test fun packagedRuntimeStartsRestartsAndPreservesPrivateData() = runBlocking {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val context=instrumentation.targetContext
        val owner=Any()
        val sentinel=File(context.filesDir,"streamgram/smoke-sentinel")
        var activity: android.app.Activity? = null
        try {
            instrumentation.runOnMainSync {
                StreamGramHost.acquire(context,owner)
                StreamGramHost.setEnabled(true)
            }
            activity = instrumentation.startActivitySync(Intent(context, StreamGramActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            instrumentation.waitForIdleSync()
            val started = withTimeout(180000) {StreamGramHost.state.first {it.optString("phase") in listOf("running", "failed")}}
            assertEquals(started.optString("error"), "running", started.optString("phase"))
            instrumentation.uiAutomation.takeScreenshot()?.let { screenshot ->
                File(context.getExternalFilesDir(null), "streamgram-smoke.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            assertTrue(StreamGramHost.api("/setup/status","GET").getBoolean("embedded"))
            assertNull(StreamGramHost.manifest.value)
            sentinel.writeText("persistent")
            instrumentation.runOnMainSync {StreamGramHost.restart()}
            delay(2000)
            withTimeout(180000) {StreamGramHost.state.first {it.optString("phase")=="running"}}
            assertEquals("persistent",sentinel.readText())
        } finally {
            sentinel.delete()
            instrumentation.runOnMainSync {activity?.finish();StreamGramHost.setEnabled(false);StreamGramHost.release(owner)}
        }
    }
}
