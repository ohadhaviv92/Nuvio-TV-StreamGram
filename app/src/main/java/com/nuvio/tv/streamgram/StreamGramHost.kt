package com.nuvio.tv.streamgram

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

object StreamGramHost {
    private lateinit var app: Context
    private val owners = mutableSetOf<Any>()
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder().callTimeout(65, TimeUnit.SECONDS).build()
    @Volatile private var bound = false
    @Volatile private var secret = ""
    private val setupMutex = Mutex()
    private var poll: Job? = null
    private val mutableState = MutableStateFlow(JSONObject().put("phase", "stopped"))
    val state = mutableState.asStateFlow()
    private val mutableManifest = MutableStateFlow<String?>(null)
    val manifest = mutableManifest.asStateFlow()
    private val stopWhenIdle = Runnable { if (owners.isEmpty()) stop() }
    val enabled: Boolean get() = ::app.isInitialized && app.getSharedPreferences("streamgram", 0).getBoolean("enabled", false)
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit
        override fun onServiceDisconnected(name: ComponentName?) {
            mutableManifest.value = null
            mutableState.value = JSONObject().put("phase", "failed").put("error", "StreamGram stopped. Select Restart StreamGram.")
            // Release a dead binding; restart remains explicit, avoiding a crash loop.
            if (bound) { runCatching { app.unbindService(this) }; bound = false }
            poll?.cancel()
        }
    }
    fun init(context: Context) { if (!::app.isInitialized) app = context.applicationContext }
    fun acquire(context: Context, owner: Any) {
        init(context); owners.add(owner); handler.removeCallbacks(stopWhenIdle)
        if (enabled && !bound) start()
    }
    fun release(owner: Any) { owners.remove(owner); if (owners.isEmpty()) handler.postDelayed(stopWhenIdle, 3000) }
    fun setEnabled(value: Boolean) {
        app.getSharedPreferences("streamgram", 0).edit().putBoolean("enabled", value).apply()
        if (value) start() else stop()
    }
    fun restart() {
        stop()
        handler.postDelayed({ if (enabled && owners.isNotEmpty()) start() }, 1000)
    }
    private fun start() {
        if (bound || owners.isEmpty()) return
        val home = File(app.filesDir, "streamgram").apply { mkdirs() }
        secret = UUID.randomUUID().toString() + UUID.randomUUID().toString()
        val selected = runCatching { JSONObject(File(home, "selection.json").readText()).getString("id") }.getOrDefault("")
        File(home, "launch.json").writeText(JSONObject().put("secret", secret).put("account", selected).toString())
        mutableState.value = JSONObject().put("phase", "starting")
        mutableManifest.value = null
        bound = app.bindService(Intent(app, StreamGramService::class.java), connection, Context.BIND_AUTO_CREATE)
        if (!bound) { mutableState.value = JSONObject().put("phase", "failed"); return }
        val began = System.currentTimeMillis()
        poll = scope.launch {
            while (isActive) {
                val current = runCatching { JSONObject(File(home, "state.json").readText()) }.getOrNull()
                if (current?.optString("nonce") == secret && System.currentTimeMillis() - current.optLong("updatedAt") < 10000) {
                    ensureActive()
                    mutableState.value = current
                    mutableManifest.value = if (current.optString("phase") == "running") current.optString("manifestUrl").takeIf { StreamGramPolicy.isManifest(it) } else null
                } else if (current != null && mutableState.value.optString("phase") == "running") {
                    mutableManifest.value = null
                    mutableState.value = JSONObject().put("phase", "failed").put("error", "StreamGram is not responding. Select Restart StreamGram.")
                }
                if (mutableState.value.optString("phase") == "starting" && System.currentTimeMillis() - began > 180000) {
                    mutableState.value = JSONObject().put("phase", "failed").put("error", "Startup timed out. Check storage and restart StreamGram.")
                }
                delay(1000)
            }
        }
    }
    private fun stop() {
        poll?.cancel(); poll = null
        mutableManifest.value = null
        mutableState.value = JSONObject().put("phase", "stopped")
        if (bound) { bound = false; runCatching { app.unbindService(connection) } }
    }
    suspend fun openSetup(): JSONObject = setupMutex.withLock {
        request(JSONObject().put("action", "openSetup"))
    }

    fun closeSetup() {
        // Queue closure before a new screen can open a session. Start on Main so
        // request's withContext(IO) always dispatches the blocking HTTP call.
        scope.launch(Dispatchers.Main.immediate) {
            setupMutex.withLock {
                runCatching { request(JSONObject().put("action", "closeSetup")) }
            }
        }
    }

    private suspend fun request(input: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val current = mutableState.value
        check(bound && current.optString("phase") == "running" && current.optString("nonce") == secret &&
            System.currentTimeMillis() - current.optLong("updatedAt") < 10000) {
            "Wait for StreamGram to start, or restart it if it failed."
        }
        val request = Request.Builder().url("http://127.0.0.1:8771/rpc").header("X-Nuvio-Host", secret)
            .post(input.toString().toRequestBody("application/json".toMediaType())).build()
        client.newCall(request).execute().use { response ->
            val result = JSONObject(response.body?.string() ?: "{}")
            check(response.isSuccessful) { result.optString("message", "StreamGram is unavailable.") }
            result
        }
    }
}
