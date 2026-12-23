package com.nuvio.tv.streamgram

object StreamGramPolicy {
    fun isManifest(url: String): Boolean = Regex("^http://127\\.0\\.0\\.1:8770/[A-Za-z0-9_-]+/manifest\\.json$").matches(url)
    fun isLocalUrl(url: String): Boolean = Regex("^https?://(?:127\\.0\\.0\\.1|localhost):8770(?=[/?#]|$)", RegexOption.IGNORE_CASE).containsMatchIn(url)
    fun cloudUrl(url: String?): String? = url?.takeUnless(::isLocalUrl)
    fun redact(url: String): String = if (isLocalUrl(url)) "http://127.0.0.1:8770/[private]" else url
}
