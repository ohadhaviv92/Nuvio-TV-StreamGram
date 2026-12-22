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
import com.nuvio.tv.core.player.ExternalPlaybackKeepAliveService

@RunWith(AndroidJUnit4::class)
class StreamGramSmokeTest {
    @Test fun packagedRuntimeStartsRestartsAndPreservesPrivateData() = runBlocking<Unit> {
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
            activity = instrumentation.startActivitySync(Intent(context, com.nuvio.tv.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            instrumentation.waitForIdleSync()
            val started = withTimeout(180000) {StreamGramHost.state.first {it.optString("phase") in listOf("running", "failed")}}
            assertEquals(started.optString("error"), "running", started.optString("phase"))
            instrumentation.uiAutomation.takeScreenshot()?.let { screenshot ->
                File(context.getExternalFilesDir(null), "streamgram-smoke.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            val setup = StreamGramHost.openSetup()
            assertTrue(setup.getString("url").contains(":8772/pair#"))
            assertTrue(setup.getLong("expires") > System.currentTimeMillis())
            fun pairingPortOpen() = runCatching {
                java.net.Socket("127.0.0.1", 8772).use { it.isConnected }
            }.getOrDefault(false)
            assertTrue(pairingPortOpen())
            instrumentation.runOnMainSync { StreamGramHost.closeSetup() }
            withTimeout(5000) { while (pairingPortOpen()) delay(100) }
            assertNull(StreamGramHost.manifest.value)
            sentinel.writeText("persistent")
            instrumentation.runOnMainSync {StreamGramHost.restart()}
            delay(2000)
            withTimeout(180000) {StreamGramHost.state.first {it.optString("phase")=="running"}}
            assertEquals("persistent",sentinel.readText())

            // Leave only the external player service as owner beyond the idle shutdown delay.
            val nonce = StreamGramHost.state.value.getString("nonce")
            instrumentation.runOnMainSync { ExternalPlaybackKeepAliveService.start(context) }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync { activity?.finish(); StreamGramHost.release(owner) }
            withTimeout(10000) { while (activity?.isDestroyed != true) delay(100) }
            delay(4000)
            assertEquals("running", StreamGramHost.state.value.optString("phase"))
            assertEquals(nonce, StreamGramHost.state.value.getString("nonce"))
            instrumentation.runOnMainSync { ExternalPlaybackKeepAliveService.stop(context) }
            withTimeout(10000) { StreamGramHost.state.first { it.optString("phase") == "stopped" } }
        } finally {
            ExternalPlaybackKeepAliveService.stop(context)
            sentinel.delete()
            instrumentation.runOnMainSync {activity?.finish();StreamGramHost.setEnabled(false);StreamGramHost.release(owner)}
        }
    }
}
