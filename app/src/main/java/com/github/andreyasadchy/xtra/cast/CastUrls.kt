package com.github.andreyasadchy.xtra.cast

import kotlin.io.encoding.Base64

object CastUrls {

    /** A Cast message is limited to 64 KB; leave room for the metadata and the rest of the LOAD request. */
    const val MAX_DATA_URL_LENGTH = 48 * 1024

    private const val HLS_DATA_PREFIX = "data:application/x-mpegURL;base64,"

    /**
     * The Default Media Receiver cannot fetch a Twitch master playlist (usher allows only twitch.tv origins), but it plays
     * one handed over as a data: URL: the variant playlists inside are absolute and served with CORS open to everyone.
     * Returns null when the playlist does not fit in a Cast message even without its session data.
     */
    fun hlsDataUrl(playlist: String): String? {
        val full = HLS_DATA_PREFIX + Base64.encode(playlist.encodeToByteArray())
        if (full.length <= MAX_DATA_URL_LENGTH) return full
        val trimmed = playlist.lineSequence()
            .filterNot { it.startsWith("#EXT-X-SESSION-DATA") }
            .joinToString("\n")
        return (HLS_DATA_PREFIX + Base64.encode(trimmed.encodeToByteArray()))
            .takeIf { it.length <= MAX_DATA_URL_LENGTH }
    }
}
