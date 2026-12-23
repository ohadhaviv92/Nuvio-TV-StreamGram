package com.nuvio.tv.updater

import com.nuvio.tv.BuildConfig
import com.nuvio.tv.data.remote.dto.GitHubAssetDto
import org.junit.Assert.*
import org.junit.Test

class StreamGramUpdaterTest {
    private fun asset(abi:String,configured:Boolean=BuildConfig.STREAMGRAM_CONFIGURED)=GitHubAssetDto(
        name="Nuvio-StreamGram-TV-1.2.0-$abi${if(configured) "-configured" else ""}.apk",
        browserDownloadUrl="https://example.test/download.apk"
    )
    @Test fun selectsDeviceArchitectureAndCredentialVariant() {
        val good=asset("arm64-v8a")
        assertEquals(good,AbiSelector.chooseBestApkAsset(listOf(asset("x86_64"),asset("arm64-v8a",!BuildConfig.STREAMGRAM_CONFIGURED),good),listOf("arm64-v8a","armeabi-v7a")))
    }
    @Test fun doesNotOfferAnIncompatibleSingleApkOrWrongVariant() {
        assertNull(AbiSelector.chooseBestApkAsset(listOf(asset("x86_64")),listOf("armeabi-v7a")))
        assertNull(AbiSelector.chooseBestApkAsset(listOf(asset("arm64-v8a",!BuildConfig.STREAMGRAM_CONFIGURED)),listOf("arm64-v8a")))
        assertNull(AbiSelector.chooseBestApkAsset(listOf(GitHubAssetDto("official-arm64-v8a.apk","https://example.test/a.apk")),listOf("arm64-v8a")))
    }
    @Test fun forkTagsRetainSemanticVersionOrdering() {
        assertEquals("1.2.0-beta.8",VersionUtils.normalize("streamgram-tv-v1.2.0-beta.8"))
        assertTrue(VersionUtils.isRemoteNewer("streamgram-tv-v1.2.0-beta.9","1.2.0-beta.8"))
        assertFalse(VersionUtils.isRemoteNewer("streamgram-tv-v1.2.0-beta.8","1.2.0-beta.8"))
    }
}
