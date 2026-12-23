package com.nuvio.tv.streamgram

/** Redact local account paths from messages and exception chains before logcat/Sentry sees them. */
object StreamGramLog {
    private val local = Regex("https?://(?:127\\.0\\.0\\.1|localhost):877[012][^\\s\\\"'<>)]*")
    fun scrub(message: String?) = message?.replace(local, "http://127.0.0.1:8770/[private]")
    private fun error(t: Throwable?): Throwable? = t?.let { Throwable(scrub(it.toString())).apply {
        stackTrace = it.stackTrace
        // Deliberately omit nested/suppressed exceptions, which can retain raw request URLs.
    } }
    fun d(tag:String?,message:String?)=android.util.Log.d(tag,scrub(message) ?: "")
    fun d(tag:String?,message:String?,t:Throwable?)=android.util.Log.d(tag,scrub(message) ?: "",error(t))
    fun i(tag:String?,message:String?)=android.util.Log.i(tag,scrub(message) ?: "")
    fun i(tag:String?,message:String?,t:Throwable?)=android.util.Log.i(tag,scrub(message) ?: "",error(t))
    fun v(tag:String?,message:String?)=android.util.Log.v(tag,scrub(message) ?: "")
    fun v(tag:String?,message:String?,t:Throwable?)=android.util.Log.v(tag,scrub(message) ?: "",error(t))
    fun w(tag:String?,message:String?)=android.util.Log.w(tag,scrub(message) ?: "")
    fun w(tag:String?,message:String?,t:Throwable?)=android.util.Log.w(tag,scrub(message) ?: "",error(t))
    fun w(tag:String?,t:Throwable?)=android.util.Log.w(tag,error(t))
    fun e(tag:String?,message:String?)=android.util.Log.e(tag,scrub(message) ?: "")
    fun e(tag:String?,message:String?,t:Throwable?)=android.util.Log.e(tag,scrub(message) ?: "",error(t))
    fun println(priority:Int,tag:String?,message:String)=android.util.Log.println(priority,tag,scrub(message) ?: "")
    fun isLoggable(tag:String?,level:Int)=android.util.Log.isLoggable(tag,level)
    fun getStackTraceString(t:Throwable?)=android.util.Log.getStackTraceString(error(t))
    const val DEBUG=android.util.Log.DEBUG
    const val VERBOSE=android.util.Log.VERBOSE
    const val INFO=android.util.Log.INFO
    const val WARN=android.util.Log.WARN
    const val ERROR=android.util.Log.ERROR
}
