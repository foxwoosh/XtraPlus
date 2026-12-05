package com.github.andreyasadchy.xtra.model.ui

import android.os.Parcelable
import com.github.andreyasadchy.xtra.kick.KickApiHelper
import com.github.andreyasadchy.xtra.platform.Platform
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import kotlinx.parcelize.Parcelize

@Parcelize
class User(
    val id: String? = null,
    val login: String? = null,
    val name: String? = null,
    var profileImageURL: String? = null,
    val type: String? = null,
    val broadcasterType: String? = null,
    val createdAt: String? = null,
    val followerCount: Int? = null,
    val bannerImageURL: String? = null,
    var lastBroadcast: String? = null,
    val isLive: Boolean? = false,
    var followedAt: String? = null,
    var accountFollow: Boolean = false,
    val localFollow: Boolean = false,
    /** TV, followed channels: the category and the viewers of the stream when the channel is live. */
    var liveGame: String? = null,
    var liveViewers: Int? = null,
    /** Configured channel broadcast title (also available when offline). */
    var broadcastTitle: String? = null,
    val platform: Platform = Platform.TWITCH,
) : Parcelable {

    val profileImage: String?
        get() = if (platform == Platform.KICK) {
            KickApiHelper.getProfileImage(profileImageURL, id, login)
        } else {
            TwitchApiHelper.getProfileImage(profileImageURL)
        }

    val uniqueKey: String
        get() = "${platform.wire}:${login?.lowercase() ?: id.orEmpty()}"
}