package com.github.andreyasadchy.xtra.model.ui

import android.os.Parcelable
import com.github.andreyasadchy.xtra.kick.KickApiHelper
import com.github.andreyasadchy.xtra.platform.Platform
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import kotlinx.parcelize.Parcelize

@Parcelize
class Game(
    val id: String? = null,
    val slug: String? = null,
    val name: String? = null,
    val boxArtURL: String? = null,
    var viewerCount: Int? = null,
    var broadcasterCount: Int? = null,
    val followerCount: Int? = null,
    var tags: List<Tag>? = null,
    val vodPosition: Int? = null,
    val vodDuration: Int? = null,
    var accountFollow: Boolean = false,
    val localFollow: Boolean = false,
    val platform: Platform = Platform.TWITCH,
    val kickId: String? = null,
    val kickSlug: String? = null,
    val kickName: String? = null,
    val platforms: Set<Platform> = setOf(platform),
) : Parcelable {

    val hasTwitch: Boolean
        get() = Platform.TWITCH in platforms

    val hasKick: Boolean
        get() = Platform.KICK in platforms

    val isDualPlatform: Boolean
        get() = hasTwitch && hasKick

    val uniqueKey: String
        get() = if (isDualPlatform) {
            "both:${slug ?: id ?: name.orEmpty()}:${kickSlug ?: kickId.orEmpty()}"
        } else {
            "${platform.wire}:${slug ?: id ?: name.orEmpty()}"
        }

    val boxArt: String?
        get() = if (platform == Platform.KICK && !hasTwitch) {
            KickApiHelper.getGameBoxArt(boxArtURL)
        } else {
            TwitchApiHelper.getGameBoxArt(boxArtURL) ?: KickApiHelper.getGameBoxArt(boxArtURL)
        }
}