package com.nuvio.tv.streamgram

object StreamGramPolicy {
    fun isManifest(url: String): Boolean = Regex("^http://127\\.0\\.0\\.1:8770/[A-Za-z0-9_-]+/manifest\\.json$").matches(url)
    fun isLocalUrl(url: String): Boolean = url.startsWith("http://127.0.0.1:8770/")
    fun redact(url: String): String = if (isLocalUrl(url)) "http://127.0.0.1:8770/[private]" else url
}
