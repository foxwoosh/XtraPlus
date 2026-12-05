package com.github.andreyasadchy.xtra.kick

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * Lightweight Kotlinx Serialization DTOs for Kick public/web v1 & v2 endpoints.
 * Tolerant to missing or evolving fields (`ignoreUnknownKeys = true` in XtraModule.json).
 */

@Serializable
data class KickThumbnailDto(
    val url: String? = null,
    val src: String? = null,
    val responsive: String? = null,
    val srcset: String? = null,
) {
    fun bestUrl(): String? {
        val candidate = url?.takeIf { it.isNotBlank() }
            ?: src?.takeIf { it.isNotBlank() }
            ?: responsive?.takeIf { it.isNotBlank() }
            ?: srcset?.substringBefore(',')?.trim()?.substringBefore(' ')?.trim()?.takeIf { it.isNotBlank() }
        return candidate?.trim()?.trimEnd(',')?.takeIf { it.startsWith("http") }
    }
}

@Serializable
data class KickCategoryDto(
    val id: Long? = null,
    val name: String? = null,
    val slug: String? = null,
    val viewers: Int? = null,
    @SerialName("category_id") val categoryId: Long? = null,
    val banner: KickThumbnailDto? = null,
    val tags: List<String>? = null,
)

@Serializable
data class KickSubcategoriesResponseDto(
    val data: List<KickCategoryDto> = emptyList(),
    @SerialName("current_page") val currentPage: Int? = null,
    @SerialName("next_page_url") val nextPageUrl: String? = null,
)

@Serializable
data class KickUserDto(
    val id: Long? = null,
    val username: String? = null,
    @SerialName("profile_pic") val profilePic: String? = null,
    @SerialName("profilepic") val profilePicAlt: String? = null,
    val bio: String? = null,
) {
    fun bestAvatar(): String? = profilePic?.takeIf { it.isNotBlank() }
        ?: profilePicAlt?.takeIf { it.isNotBlank() }
}

@Serializable
data class KickChatroomDto(
    val id: Long? = null,
    @SerialName("slow_mode") val slowMode: Boolean? = null,
    @SerialName("followers_mode") val followersMode: Boolean? = null,
    @SerialName("subscribers_mode") val subscribersMode: Boolean? = null,
    @SerialName("emotes_mode") val emotesMode: Boolean? = null,
    @SerialName("message_interval") val messageInterval: Int? = null,
)

@Serializable
data class KickChannelBriefDto(
    val id: Long? = null,
    @SerialName("user_id") val userId: Long? = null,
    val slug: String? = null,
    val username: String? = null,
    @SerialName("playback_url") val playbackUrl: String? = null,
    @SerialName("followers_count") val followersCount: Int? = null,
    val verified: JsonElement? = null,
    val user: KickUserDto? = null,
    val chatroom: KickChatroomDto? = null,
)

@Serializable
data class KickLivestreamDto(
    val id: Long? = null,
    val slug: String? = null,
    @SerialName("channel_id") val channelId: Long? = null,
    @SerialName("session_title") val sessionTitle: String? = null,
    @SerialName("is_live") val isLive: Boolean? = null,
    @SerialName("viewer_count") val viewerCount: Int? = null,
    val viewers: Int? = null,
    val language: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("start_time") val startTime: String? = null,
    val thumbnail: KickThumbnailDto? = null,
    val tags: List<String>? = null,
    val categories: List<KickCategoryDto>? = null,
    val channel: KickChannelBriefDto? = null,
) {
    fun bestViewers(): Int = viewerCount ?: viewers ?: 0
}

@Serializable
data class KickLivestreamsResponseDto(
    val data: List<KickLivestreamDto> = emptyList(),
    @SerialName("current_page") val currentPage: Int? = null,
    @SerialName("next_page_url") val nextPageUrl: String? = null,
)

@Serializable
data class KickWebLivestreamItemDto(
    val id: Long? = null,
    val slug: String? = null,
    val title: String? = null,
    @SerialName("session_title") val sessionTitle: String? = null,
    @SerialName("viewer_count") val viewerCount: Int? = null,
    val language: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    val thumbnail: KickThumbnailDto? = null,
    val category: KickCategoryDto? = null,
    val categories: List<KickCategoryDto>? = null,
    val channel: KickChannelBriefDto? = null,
    val tags: List<String>? = null,
)

@Serializable
data class KickWebLivestreamsDataDto(
    val livestreams: List<KickWebLivestreamItemDto> = emptyList(),
    @SerialName("next_cursor") val nextCursor: String? = null,
)

@Serializable
data class KickWebLivestreamsResponseDto(
    val data: KickWebLivestreamsDataDto? = null,
)

@Serializable
data class KickChannelDetailDto(
    val id: Long? = null,
    @SerialName("user_id") val userId: Long? = null,
    val slug: String? = null,
    @SerialName("playback_url") val playbackUrl: String? = null,
    @SerialName("followers_count") val followersCount: Int? = null,
    @SerialName("banner_image") val bannerImage: KickThumbnailDto? = null,
    val verified: JsonElement? = null,
    val user: KickUserDto? = null,
    val chatroom: KickChatroomDto? = null,
    val livestream: KickLivestreamDto? = null,
)

@Serializable
data class KickVodVideoInnerDto(
    val id: Long? = null,
    val uuid: String? = null,
    val views: Int? = null,
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class KickChannelVideoDto(
    val id: Long? = null,
    val slug: String? = null,
    @SerialName("session_title") val sessionTitle: String? = null,
    val source: String? = null,
    val duration: Long? = null,
    val views: Int? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("start_time") val startTime: String? = null,
    val thumbnail: KickThumbnailDto? = null,
    val categories: List<KickCategoryDto>? = null,
    val video: KickVodVideoInnerDto? = null,
)

@Serializable
data class KickClipChannelDto(
    val id: Long? = null,
    val username: String? = null,
    val slug: String? = null,
    @SerialName("profile_picture") val profilePicture: String? = null,
)

@Serializable
data class KickClipDto(
    val id: String? = null,
    val title: String? = null,
    @SerialName("clip_url") val clipUrl: String? = null,
    @SerialName("video_url") val videoUrl: String? = null,
    @SerialName("thumbnail_url") val thumbnailUrl: String? = null,
    val duration: Int? = null,
    val views: Int? = null,
    @SerialName("view_count") val viewCount: Int? = null,
    @SerialName("created_at") val createdAt: String? = null,
    val category: KickCategoryDto? = null,
    val channel: KickClipChannelDto? = null,
)

@Serializable
data class KickClipsResponseDto(
    val clips: List<KickClipDto> = emptyList(),
    val nextCursor: String? = null,
)

@Serializable
data class KickFollowedChannelDto(
    @SerialName("is_live") val isLive: Boolean? = null,
    @SerialName("profile_picture") val profilePicture: String? = null,
    @SerialName("channel_slug") val channelSlug: String? = null,
    @SerialName("user_username") val userUsername: String? = null,
    @SerialName("session_title") val sessionTitle: String? = null,
    @SerialName("viewer_count") val viewerCount: Int? = null,
    @SerialName("category_name") val categoryName: String? = null,
    @SerialName("category_slug") val categorySlug: String? = null,
    val id: Long? = null,
    @SerialName("channel_id") val channelId: Long? = null,
    @SerialName("user_id") val userId: Long? = null,
)

@Serializable
data class KickFollowedResponseDto(
    val channels: List<KickFollowedChannelDto> = emptyList(),
    val nextCursor: Long? = null,
)

/** Parsed live Kick chat message delivered over Centrifugo or history API. */
data class KickParsedChatMessage(
    val id: String,
    val chatroomId: String,
    val content: String,
    val createdAt: String?,
    val senderId: String?,
    val senderUsername: String,
    val senderSlug: String?,
    val senderColor: String?,
    val badges: List<KickParsedBadge>,
    val replyMessageId: String? = null,
    val replySenderUsername: String? = null,
    val replyContent: String? = null,
)

data class KickParsedBadge(
    val type: String,
    val text: String? = null,
    val count: Int? = null,
)

data class KickNativeEmote(
    val id: String,
    val name: String,
    val channelId: String? = null,
    val subscribersOnly: Boolean = false,
) {
    val imageUrl: String get() = "https://files.kick.com/emotes/$id/fullsize"
}
