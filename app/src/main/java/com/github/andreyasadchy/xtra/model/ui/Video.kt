package com.github.andreyasadchy.xtra.model.ui

import android.os.Parcelable
import com.github.andreyasadchy.xtra.kick.KickApiHelper
import com.github.andreyasadchy.xtra.platform.Platform
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import kotlinx.parcelize.Parcelize

@Parcelize
class Video(
    val id: String? = null,
    val channelId: String? = null,
    val channelLogin: String? = null,
    val channelName: String? = null,
    var channelImageURL: String? = null,
    var gameId: String? = null,
    var gameSlug: String? = null,
    var gameName: String? = null,
    val title: String? = null,
    val thumbnailURL: String? = null,
    val createdAt: String? = null,
    val viewCount: Int? = null,
    val durationSeconds: Int? = null,
    val type: String? = null,
    val animatedPreviewURL: String? = null,
    val subOnly: Boolean = false,
    val platform: Platform = Platform.TWITCH,
    val kickPlaybackUrl: String? = null,
) : Parcelable {

    val channelImage: String?
        get() = if (platform == Platform.KICK) {
            KickApiHelper.getProfileImage(channelImageURL, channelId, channelLogin)
        } else {
            TwitchApiHelper.getProfileImage(channelImageURL)
        }

    val thumbnail: String?
        get() = if (platform == Platform.KICK) {
            KickApiHelper.getVideoThumbnail(thumbnailURL)
        } else {
            TwitchApiHelper.getVideoThumbnail(thumbnailURL)
        }

    val uniqueKey: String
        get() = "${platform.wire}:${id.orEmpty()}"
}