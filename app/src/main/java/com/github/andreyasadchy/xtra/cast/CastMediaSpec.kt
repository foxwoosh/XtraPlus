package com.github.andreyasadchy.xtra.cast

/**
 * What to play on the Cast receiver, without Android or Cast SDK classes so it can be unit tested.
 * Turned into a MediaInfo by [CastManager].
 */
data class CastMediaSpec(
    /** Playlist or file URL; a live master playlist is sent as a data: URL (see [CastUrls.hlsDataUrl]). */
    val url: String,
    val mimeType: String,
    val live: Boolean,
    /** Kind and id of the content, stored in customData to recognize the session later (e.g. after the app restarts). */
    val contentKind: Kind,
    val contentId: String,
    val title: String? = null,
    val subtitle: String? = null,
    val imageUrl: String? = null,
    val startPositionMs: Long = 0,
) {
    enum class Kind(val key: String) {
        STREAM("stream"),
        CLIP("clip");

        companion object {
            fun fromKey(key: String?) = entries.find { it.key == key }
        }
    }

    companion object {
        const val MIME_HLS = "application/x-mpegURL"
        const val MIME_MP4 = "video/mp4"
        const val CUSTOM_DATA_KIND = "xtraKind"
        const val CUSTOM_DATA_ID = "xtraId"
    }
}
