package com.nuvio.tv.streamgram

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Process
import org.json.JSONObject
import java.io.File
import java.security.DigestOutputStream
import java.security.MessageDigest

/** Native Node is initialized once in this disposable, non-exported process. */
class StreamGramService : Service() {
    private external fun startNode(script: String, home: String): Int
    override fun onCreate() {
        super.onCreate()
        Thread({
            val home = File(filesDir, "streamgram").apply { mkdirs() }
            try {
                val inventory = assets.open("streamgram/integrity.json").bufferedReader().use { it.readText() }
                val identity = sha(inventory.toByteArray())
                val resources = File(filesDir, "streamgram-runtime")
                if (File(resources, ".prepared").takeIf { it.exists() }?.readText() != identity) {
                    resources.deleteRecursively()
                    resources.mkdirs()
                    val hashes = JSONObject(inventory)
                    val digest = MessageDigest.getInstance("SHA-256")
                    val buffer = ByteArray(65536)
                    for (name in hashes.keys()) {
                        val output = File(resources, name)
                        require(output.canonicalPath.startsWith(resources.canonicalPath + "/"))
                        output.parentFile?.mkdirs()
                        assets.open("streamgram/$name").use { input ->
                            DigestOutputStream(output.outputStream(), digest).use { out ->
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    out.write(buffer, 0, count)
                                }
                            }
                        }
                        // digest() resets the hash for the next asset.
                        require(hex(digest.digest()) == hashes.getString(name))
                    }
                    File(resources, ".prepared").writeText(identity)
                }
                System.loadLibrary("node")
                System.loadLibrary("streamgram_host")
                val result = startNode(File(resources, "tv-bootstrap.cjs").absolutePath, home.absolutePath)
                error("Node exited ($result)")
            } catch (failure: Throwable) {
                val launch = runCatching { JSONObject(File(home, "launch.json").readText()) }.getOrNull()
                val state = JSONObject().put("phase", "failed").put("nonce", launch?.optString("secret"))
                    .put("updatedAt", System.currentTimeMillis()).put("error", "StreamGram could not start (${failure.javaClass.simpleName}). Check storage and restart it.")
                File(home, "state.json.tmp").writeText(state.toString())
                File(home, "state.json.tmp").renameTo(File(home, "state.json"))
            }
        }, "StreamGramNode").start()
    }
    override fun onBind(intent: Intent?): IBinder = Binder()
    override fun onUnbind(intent: Intent?): Boolean {
        // Killing only this service process closes sockets and permits a fresh Node initialization.
        Process.killProcess(Process.myPid())
        return false
    }
    private fun sha(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        val digits = "0123456789abcdef"
        for (byte in bytes) {
            append(digits[(byte.toInt() and 0xff) ushr 4])
            append(digits[byte.toInt() and 15])
        }
    }
}
