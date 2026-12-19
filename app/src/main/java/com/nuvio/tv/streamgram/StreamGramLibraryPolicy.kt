package com.nuvio.tv.streamgram

import com.nuvio.tv.domain.model.SavedLibraryItem

/** Local source addresses carry account tokens and cannot be used by another device. */
internal fun SavedLibraryItem.forStreamGramCloudSync(): SavedLibraryItem = copy(
    addonBaseUrl = StreamGramPolicy.cloudUrl(addonBaseUrl),
    poster = StreamGramPolicy.cloudUrl(poster),
    background = StreamGramPolicy.cloudUrl(background),
    logo = StreamGramPolicy.cloudUrl(logo)
)
