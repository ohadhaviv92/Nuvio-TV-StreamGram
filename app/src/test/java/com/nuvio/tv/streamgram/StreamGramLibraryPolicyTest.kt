package com.nuvio.tv.streamgram

import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.SavedLibraryItem
import org.junit.Assert.*
import org.junit.Test

class StreamGramLibraryPolicyTest {
    @Test fun cloudFavoriteRetainsMetadataAndRemovesLocalSourceAndArtwork() {
        val item=SavedLibraryItem(
            id="tt1234567",type="movie",name="Example",poster="https://images.example/poster.jpg",
            posterShape=PosterShape.POSTER,background="http://127.0.0.1:8770/private/background",
            description="Description",releaseInfo="2026",imdbRating=8f,genres=listOf("Drama"),
            addonBaseUrl="http://localhost:8770/private",logo="http://127.0.0.1:8770/private/logo",addedAt=1234L
        )
        val outbound=item.forStreamGramCloudSync()
        assertEquals(item.id,outbound.id);assertEquals(item.name,outbound.name)
        assertEquals(item.poster,outbound.poster);assertEquals(item.genres,outbound.genres)
        assertEquals(item.addedAt,outbound.addedAt);assertEquals(item.description,outbound.description)
        assertNull(outbound.addonBaseUrl);assertNull(outbound.background);assertNull(outbound.logo)
        assertNotNull(item.addonBaseUrl) // Local playback metadata remains private and usable.
    }
    @Test fun reservedLoopbackAddressesAreFilteredWithoutChangingRemoteSources() {
        for(url in listOf("http://127.0.0.1:8770","http://localhost:8770/account","HTTP://LOCALHOST:8770/?account=private")) assertNull(StreamGramPolicy.cloudUrl(url))
        for(url in listOf("https://addons.example/account","http://127.0.0.1:8770.example.org/account","http://127.0.0.1:9000/account")) assertEquals(url,StreamGramPolicy.cloudUrl(url))
        assertNull(StreamGramPolicy.cloudUrl(null))
    }
}
