package com.nuvio.tv.streamgram

import org.junit.Assert.*
import org.junit.Test

class StreamGramPolicyTest {
    @Test fun onlyPrivateLoopbackManifestsAreAccepted() {
        assertTrue(StreamGramPolicy.isManifest("http://127.0.0.1:8770/account_1/manifest.json"))
        for(url in listOf("http://example.org/account/manifest.json","http://127.0.0.1:8770.evil.test/a/manifest.json","http://127.0.0.1:8770/a/manifest.json?token=x","http://127.0.0.1:8770/a/b/manifest.json")) assertFalse(url,StreamGramPolicy.isManifest(url))
    }
    @Test fun logsRemoveAccountAndQueryPaths() {
        val raw="Failed http://127.0.0.1:8770/private_account/watch/123?session=secret after retry"
        val redacted=StreamGramLog.scrub(raw)!!
        assertFalse(redacted.contains("private_account"));assertFalse(redacted.contains("secret"));assertTrue(redacted.endsWith("after retry"))
    }
}
