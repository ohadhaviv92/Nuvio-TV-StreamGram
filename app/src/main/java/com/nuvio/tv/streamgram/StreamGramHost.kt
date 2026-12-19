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
    suspend fun rpc(input: JSONObject): JSONObject {
        return if (input.optString("action") in listOf("openSetup", "closeSetup")) {
            setupMutex.withLock { request(input) }
        } else request(input)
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
    suspend fun api(path: String, method: String = "POST", payload: JSONObject = JSONObject()): JSONObject {
        val result = rpc(JSONObject().put("action", "api").put("path", path).put("method", method).put("payload", payload))
        val data = result.optJSONObject("data") ?: JSONObject()
        check(result.optInt("code") in 200..299) {
            when (result.optInt("code")) {
                401, 403 -> "Unlock StreamGram with its admin password, or complete setup on your phone."
                429 -> "Too many attempts. Wait before trying again."
                else -> "Could not complete the request. Check the values, QR expiry, and connection; then retry."
            }
        }
        return data
    }
    suspend fun selectAccount(id: String) { rpc(JSONObject().put("action", "account").put("id", id)); withContext(Dispatchers.Main) { restart() } }
    fun closeSetup() { scope.launch(start = CoroutineStart.UNDISPATCHED) { runCatching { rpc(JSONObject().put("action", "closeSetup")) } } }
}
