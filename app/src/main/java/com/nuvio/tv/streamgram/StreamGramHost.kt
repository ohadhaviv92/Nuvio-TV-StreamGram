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
    private val startup = StreamGramStartup()
    val startupPending = startup.pending
    internal val sourcesPending = startup.sourcesPending

    // The initial deadline includes application startup. A stopped server needs a fresh check.
    fun beginStartup(launchedAt: Long) {
        if (!enabled) return
        startup.begin(scope, android.os.SystemClock.elapsedRealtime() - launchedAt,
            waitForConnection = StreamGramOption.WaitForConnection.enabled.value,
            hasSavedAccount = ::hasSavedAccount)
    }

    private fun hasSavedAccount(): Boolean {
        val home = File(app.filesDir, "streamgram")
        if (File(home, "paused.json").exists()) return false
        return runCatching {
            val config = JSONObject(File(home, "data/config.json").readText())
            val telegram = config.optJSONObject("telegram")
            if (!com.nuvio.tv.BuildConfig.STREAMGRAM_CONFIGURED &&
                ((telegram?.optInt("apiId") ?: 0) <= 0 || telegram?.optString("apiHash").isNullOrBlank() ||
                    config.optJSONObject("tmdb")?.optString("bearerToken").isNullOrBlank())) return false
            val users = config.getJSONObject("users")
            val accounts = users.keys().asSequence().filter { key ->
                val user = users.getJSONObject(key)
                user.optString("sessionString", "").isNotBlank() && user.optString("token", "").isNotBlank()
            }.toList()
            val selection = File(home, "selection.json")
            val selected = if (selection.exists()) JSONObject(selection.readText()).optString("id") else ""
            accounts.size == 1 || selected in accounts
        }.getOrDefault(false)
    }

    fun addonLoaded(url: String, success: Boolean) {
        if (manifest.value == url) startup.addonLoaded(success)
    }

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
    private val stopWhenIdle = Runnable {
        if (owners.isEmpty() && bound) {
            stop()
            startup.stoppedWhenIdle()
        }
    }
    val enabled: Boolean get() = ::app.isInitialized && app.getSharedPreferences("streamgram", 0).getBoolean("enabled", false)
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit
        override fun onServiceDisconnected(name: ComponentName?) {
            startup.finish()
            mutableManifest.value = null
            mutableState.value = JSONObject().put("phase", "failed").put("error", "StreamGram stopped. Select Restart StreamGram.")
            // Release a dead binding; restart remains explicit, avoiding a crash loop.
            if (bound) { runCatching { app.unbindService(this) }; bound = false }
            poll?.cancel()
        }
    }
    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        val store = app.getSharedPreferences("streamgram", 0)
        StreamGramOption.entries.forEach { it.load(store) }
    }
    fun acquire(context: Context, owner: Any) {
        init(context); owners.add(owner); handler.removeCallbacks(stopWhenIdle)
        if (enabled && !bound) {
            beginStartup(android.os.SystemClock.elapsedRealtime())
            start()
        }
    }
    fun release(owner: Any) { if (owners.remove(owner) && owners.isEmpty()) handler.postDelayed(stopWhenIdle, 3000) }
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
        File(home, "launch.json").writeText(JSONObject()
            .put("secret", secret)
            .put("account", selected)
            .put("compileCache", File(app.codeCacheDir, "streamgram").absolutePath)
            .toString())
        mutableState.value = JSONObject().put("phase", "starting")
        mutableManifest.value = null
        bound = app.bindService(Intent(app, StreamGramService::class.java), connection, Context.BIND_AUTO_CREATE)
        if (!bound) { startup.finish(); mutableState.value = JSONObject().put("phase", "failed"); return }
        val began = System.currentTimeMillis()
        poll = scope.launch {
            while (isActive) {
                val current = runCatching { JSONObject(File(home, "state.json").readText()) }.getOrNull()
                if (current?.optString("nonce") == secret && System.currentTimeMillis() - current.optLong("updatedAt") < 10000) {
                    ensureActive()
                    mutableState.value = current
                    if (sourcesPending.value) {
                        when (current.optString("phase")) {
                            "failed" -> startup.finish()
                            "running" -> startup.serverReady(
                                usable = !current.optBoolean("paused") &&
                                    StreamGramPolicy.isManifest(current.optString("manifestUrl")),
                                connecting = current.optBoolean("connectionPending"),
                                connected = current.optBoolean("connected"),
                            )
                        }
                    }
                    mutableManifest.value = if (current.optString("phase") == "running") current.optString("manifestUrl").takeIf { StreamGramPolicy.isManifest(it) } else null
                } else if (current != null && mutableState.value.optString("phase") == "running") {
                    startup.finish()
                    mutableManifest.value = null
                    mutableState.value = JSONObject().put("phase", "failed").put("error", "StreamGram is not responding. Select Restart StreamGram.")
                }
                if (mutableState.value.optString("phase") == "starting" && System.currentTimeMillis() - began > 180000) {
                    mutableState.value = JSONObject().put("phase", "failed").put("error", "Startup timed out. Check storage and restart StreamGram.")
                }
                delay(if (sourcesPending.value) 200L else 1000L)
            }
        }
    }
    private fun stop() {
        startup.finish()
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
