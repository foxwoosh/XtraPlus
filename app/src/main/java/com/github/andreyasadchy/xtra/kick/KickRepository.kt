package com.github.andreyasadchy.xtra.kick

import android.content.Context
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.ui.Clip
import com.github.andreyasadchy.xtra.model.ui.Game
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.model.ui.User
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.platform.Platform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Isolated Kick data repository returning XtraPlus UI models tagged with [Platform.KICK].
 * Completely decoupled from Twitch GraphQL / Helix repositories.
 */
class KickRepository(
    private val context: Context,
    private val http: KickHttpClient,
    private val authManager: KickAuthManager,
    private val json: Json,
) {

    data class PageResult<T>(
        val items: List<T>,
        val nextPage: Int? = null,
        val nextCursor: String? = null,
    )

    data class ChannelInfo(
        val channelId: String,
        val userId: String?,
        val slug: String,
        val username: String,
        val avatarUrl: String?,
        val bannerUrl: String?,
        val bio: String?,
        val followersCount: Int?,
        val isLive: Boolean,
        val playbackUrl: String?,
        val chatroomId: String?,
        val liveStream: Stream?,
    )

    private data class CachedChannel(
        val info: ChannelInfo,
        val fetchedAtMs: Long,
    )

    private val channelCache = ConcurrentHashMap<String, CachedChannel>()

    companion object {
        private const val CHANNEL_CACHE_TTL_MS = 30_000L
        private const val TYPESENSE_API_KEY = "n1gq4380928374982374" // fallback; website search is preferred first
    }

    private fun enc(value: String): String = URLEncoder.encode(value.trim(), "UTF-8")

    // =========================================================================
    // Browse: Top Live Streams & Category Streams
    // =========================================================================

    suspend fun getTopStreams(
        page: Int = 1,
        limit: Int = 24,
        categorySlug: String? = null,
        languageCode: String? = null,
        sort: String = "desc",
    ): PageResult<Stream> = withContext(Dispatchers.IO) {
        val targetLang = KickApiHelper.normalizeLanguageCode(languageCode)
        val isAsc = sort.equals("asc", ignoreCase = true)
        val isRecent = sort.equals("recent", ignoreCase = true)
        val kickLangName = KickApiHelper.toKickLanguageQuery(targetLang)
        val localePath = targetLang?.takeIf { it.length == 2 } ?: "en"

        suspend fun fetchPrimaryPage(p: Int): PageResult<Stream>? {
            val params = LinkedHashMap<String, String>()
            params["page"] = p.coerceAtLeast(1).toString()
            params["limit"] = limit.coerceIn(1, 50).toString()
            params["sort"] = if (isAsc) "asc" else "desc"
            if (!categorySlug.isNullOrBlank()) {
                params["subcategory"] = categorySlug.trim()
            }
            if (!kickLangName.isNullOrBlank()) {
                params["language"] = kickLangName
                params["strict"] = "true"
            }
            val query = params.entries.joinToString("&", "?") { "${it.key}=${enc(it.value)}" }
            return runCatching {
                val raw = http.get("https://kick.com/stream/livestreams/$localePath$query")
                val dto = json.decodeFromString<KickLivestreamsResponseDto>(raw)
                val streams = dto.data.mapNotNull { it.toUiStream() }
                val next = if (!dto.nextPageUrl.isNullOrBlank() && streams.isNotEmpty()) p + 1 else null
                PageResult(streams, nextPage = next)
            }.getOrNull()
        }

        fun matchesLanguage(stream: Stream): Boolean {
            if (targetLang == null) return true
            return stream.language.equals(targetLang, ignoreCase = true)
        }

        fun applySort(items: List<Stream>): List<Stream> = when {
            isRecent -> items.sortedByDescending { it.createdAt ?: "" }
            isAsc -> items.sortedBy { it.viewerCount ?: 0 }
            else -> items
        }

        // Primary browse endpoint (`kick.com/stream/livestreams/{locale}`)
        val collected = LinkedHashMap<String, Stream>()
        var currentPage = page.coerceAtLeast(1)
        var nextPage: Int? = null
        val maxScanPages = if (targetLang != null) 4 else 1
        var scanned = 0
        while (scanned < maxScanPages) {
            scanned++
            val res = fetchPrimaryPage(currentPage) ?: break
            nextPage = res.nextPage
            for (s in res.items) {
                if (matchesLanguage(s)) {
                    collected.putIfAbsent(s.uniqueKey, s)
                }
            }
            if (collected.size >= limit || nextPage == null) break
            currentPage = nextPage
        }

        if (collected.isNotEmpty() || (targetLang == null && page > 1)) {
            return@withContext PageResult(applySort(collected.values.toList()), nextPage = nextPage)
        }

        // Fallback to web.kick.com/api/v1/livestreams
        val fallbackParams = LinkedHashMap<String, String>()
        fallbackParams["limit"] = limit.coerceIn(1, 50).toString()
        fallbackParams["sort"] = if (isAsc) "viewer_count_asc" else "viewer_count_desc"
        if (!categorySlug.isNullOrBlank()) fallbackParams["category"] = categorySlug.trim()
        if (!targetLang.isNullOrBlank()) fallbackParams["language"] = targetLang
        val fallbackQuery = fallbackParams.entries.joinToString("&", "?") { "${it.key}=${enc(it.value)}" }
        val raw = runCatching { http.get("https://web.kick.com/api/v1/livestreams$fallbackQuery") }.getOrNull()
            ?: return@withContext PageResult(emptyList(), nextPage = null)
        val dto = runCatching { json.decodeFromString<KickWebLivestreamsResponseDto>(raw) }.getOrNull()
            ?: return@withContext PageResult(emptyList(), nextPage = null)
        val items = dto.data?.livestreams.orEmpty()
            .mapNotNull { it.toUiStream() }
            .filter(::matchesLanguage)
        PageResult(applySort(items), nextPage = null, nextCursor = dto.data?.nextCursor)
    }

    // =========================================================================
    // Browse: Categories (Subcategories)
    // =========================================================================

    suspend fun getCategories(page: Int = 1, limit: Int = 30): PageResult<Game> = withContext(Dispatchers.IO) {
        val raw = http.get("https://kick.com/api/v1/subcategories?page=${page.coerceAtLeast(1)}&limit=${limit.coerceIn(1, 60)}")
        val dto = json.decodeFromString<KickSubcategoriesResponseDto>(raw)
        val games = dto.data.mapNotNull { it.toUiGame() }
        val next = if (!dto.nextPageUrl.isNullOrBlank() && games.isNotEmpty()) page + 1 else null
        PageResult(games, nextPage = next)
    }

    suspend fun getCategoryBySlug(slug: String): Game? = withContext(Dispatchers.IO) {
        val clean = slug.trim().takeIf { it.isNotEmpty() } ?: return@withContext null
        runCatching {
            val raw = http.get("https://kick.com/api/v1/subcategories/${enc(clean)}")
            json.decodeFromString<KickCategoryDto>(raw).toUiGame()
        }.getOrNull()
    }

    // =========================================================================
    // Channel details, Playback URL, Chatroom ID
    // =========================================================================

    fun getCachedChannel(slug: String): ChannelInfo? {
        val key = slug.trim().lowercase()
        val entry = channelCache[key] ?: return null
        return if (System.currentTimeMillis() - entry.fetchedAtMs <= CHANNEL_CACHE_TTL_MS) entry.info else null
    }

    suspend fun getChannel(slug: String, forceRefresh: Boolean = false): ChannelInfo? = withContext(Dispatchers.IO) {
        val normalized = slug.trim().lowercase()
        if (normalized.isEmpty()) return@withContext null
        if (!forceRefresh) {
            getCachedChannel(normalized)?.let { return@withContext it }
        }
        val raw = http.get("https://kick.com/api/v2/channels/${enc(normalized)}")
        val dto = json.decodeFromString<KickChannelDetailDto>(raw)
        val info = dto.toChannelInfo() ?: return@withContext null
        channelCache[normalized] = CachedChannel(info, System.currentTimeMillis())
        info
    }

    suspend fun getLivePlaybackUrl(slug: String): String? {
        return getChannel(slug, forceRefresh = true)?.playbackUrl
    }

    // =========================================================================
    // VODs & Clips
    // =========================================================================

    suspend fun getChannelVideos(slug: String): List<Video> = withContext(Dispatchers.IO) {
        val normalized = slug.trim().lowercase()
        if (normalized.isEmpty()) return@withContext emptyList()
        val channelInfo = runCatching { getChannel(normalized) }.getOrNull()
        val raw = http.get("https://kick.com/api/v2/channels/${enc(normalized)}/videos")
        parseChannelVideosJson(
            raw = raw,
            slug = normalized,
            channelId = channelInfo?.channelId,
            channelName = channelInfo?.username,
            channelAvatar = channelInfo?.avatarUrl,
            json = json,
        )
    }

    suspend fun getVodPlaybackUrl(videoUuid: String): String? = withContext(Dispatchers.IO) {
        val clean = videoUuid.trim().takeIf { it.isNotEmpty() } ?: return@withContext null
        val urls = listOf(
            "https://kick.com/api/v1/video/${enc(clean)}",
            "https://web.kick.com/api/v1/video/${enc(clean)}",
        )
        for (url in urls) {
            val found = runCatching {
                val raw = http.get(url)
                val obj = json.parseToJsonElement(raw) as? JsonObject ?: return@runCatching null
                obj["source"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: (obj["data"] as? JsonObject)?.get("source")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            }.getOrNull()
            if (!found.isNullOrBlank()) return@withContext found
        }
        null
    }

    suspend fun getChannelClips(
        slug: String,
        sort: String = "view",
        time: String = "all",
        cursor: String? = null,
    ): PageResult<Clip> = withContext(Dispatchers.IO) {
        val normalized = slug.trim().lowercase()
        if (normalized.isEmpty()) return@withContext PageResult(emptyList())
        val query = buildString {
            append("?sort=").append(enc(sort))
            append("&time=").append(enc(time))
            if (!cursor.isNullOrBlank()) append("&cursor=").append(enc(cursor))
        }
        val raw = http.get("https://kick.com/api/v2/channels/${enc(normalized)}/clips$query")
        val dto = json.decodeFromString<KickClipsResponseDto>(raw)
        val clips = dto.clips.mapNotNull { it.toUiClip(defaultSlug = normalized) }
        PageResult(clips, nextCursor = dto.nextCursor)
    }

    suspend fun getCategoryClips(
        categorySlug: String,
        sort: String = "view",
        time: String = "all",
        cursor: String? = null,
    ): PageResult<Clip> = withContext(Dispatchers.IO) {
        val clean = categorySlug.trim()
        if (clean.isEmpty()) return@withContext PageResult(emptyList())
        val query = buildString {
            append("?sort=").append(enc(sort))
            append("&time=").append(enc(time))
            if (!cursor.isNullOrBlank()) append("&cursor=").append(enc(cursor))
        }
        val raw = http.get("https://kick.com/api/v2/categories/${enc(clean)}/clips$query")
        val dto = json.decodeFromString<KickClipsResponseDto>(raw)
        val clips = dto.clips.mapNotNull { it.toUiClip(defaultSlug = null) }
        PageResult(clips, nextCursor = dto.nextCursor)
    }

    suspend fun getClipPlaybackUrl(clipId: String): String? = withContext(Dispatchers.IO) {
        val clean = clipId.trim().takeIf { it.isNotEmpty() } ?: return@withContext null
        runCatching {
            val raw = http.get("https://kick.com/api/v2/clips/${enc(clean)}")
            val root = json.parseToJsonElement(raw) as? JsonObject ?: return@runCatching null
            val clipObj = (root["clip"] as? JsonObject) ?: root
            clipObj["clip_url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: clipObj["video_url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    // =========================================================================
    // Search (Channels, Categories, Live Streams)
    // =========================================================================

    data class SearchBundle(
        val channels: List<User>,
        val streams: List<Stream>,
        val categories: List<Game>,
    )

    suspend fun search(query: String): SearchBundle = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext SearchBundle(emptyList(), emptyList(), emptyList())

        val channels = mutableListOf<User>()
        val streams = mutableListOf<Stream>()
        val categories = mutableListOf<Game>()

        // Kick web search endpoint
        runCatching {
            val raw = http.get("https://kick.com/api/search?searched_word=${enc(q)}")
            val root = json.parseToJsonElement(raw) as? JsonObject ?: return@runCatching
            val chArray = (root["channels"] as? JsonArray).orEmpty()
            for (el in chArray) {
                val obj = el as? JsonObject ?: continue
                val slug = obj["slug"]?.jsonPrimitive?.contentOrNull ?: continue
                val username = obj["username"]?.jsonPrimitive?.contentOrNull ?: slug
                val id = obj["id"]?.jsonPrimitive?.contentOrNull
                val avatar = obj["profile_pic"]?.jsonPrimitive?.contentOrNull
                    ?: (obj["user"] as? JsonObject)?.get("profile_pic")?.jsonPrimitive?.contentOrNull
                val isLive = obj["is_live"]?.jsonPrimitive?.booleanOrNull == true
                val followers = obj["followersCount"]?.jsonPrimitive?.intOrNull
                    ?: obj["followers_count"]?.jsonPrimitive?.intOrNull
                channels.add(
                    User(
                        id = id,
                        login = slug,
                        name = username,
                        profileImageURL = avatar,
                        followerCount = followers,
                        isLive = isLive,
                        platform = Platform.KICK,
                    )
                )
            }
            val catArray = (root["categories"] as? JsonArray).orEmpty()
            for (el in catArray) {
                val obj = el as? JsonObject ?: continue
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: continue
                val slug = obj["slug"]?.jsonPrimitive?.contentOrNull
                val id = obj["id"]?.jsonPrimitive?.contentOrNull
                val banner = (obj["banner"] as? JsonObject)?.get("src")?.jsonPrimitive?.contentOrNull
                    ?: (obj["banner"] as? JsonObject)?.get("url")?.jsonPrimitive?.contentOrNull
                    ?: obj["src"]?.jsonPrimitive?.contentOrNull
                val viewers = obj["viewers"]?.jsonPrimitive?.intOrNull
                categories.add(
                    Game(
                        id = id,
                        slug = slug,
                        name = name,
                        boxArtURL = banner,
                        viewerCount = viewers,
                        platform = Platform.KICK,
                        kickId = id,
                        kickSlug = slug,
                        kickName = name,
                        platforms = setOf(Platform.KICK),
                    )
                )
            }
        }

        // Also match live streams from search channels that are currently live
        for (ch in channels.filter { it.isLive == true }.take(12)) {
            val slug = ch.login ?: continue
            runCatching { getChannel(slug)?.liveStream }.getOrNull()?.let { streams.add(it) }
        }

        // Exact channel slug direct lookup fallback when search returned nothing
        if (channels.isEmpty() && !q.contains(' ')) {
            runCatching { getChannel(q.lowercase()) }.getOrNull()?.let { info ->
                channels.add(
                    User(
                        id = info.channelId,
                        login = info.slug,
                        name = info.username,
                        profileImageURL = info.avatarUrl,
                        bannerImageURL = info.bannerUrl,
                        followerCount = info.followersCount,
                        isLive = info.isLive,
                        platform = Platform.KICK,
                    )
                )
                info.liveStream?.let { streams.add(it) }
            }
        }

        SearchBundle(channels = channels, streams = streams, categories = categories)
    }

    // =========================================================================
    // Account, Follows, Follow / Unfollow
    // =========================================================================

    suspend fun getAuthenticatedUser(): KickAuthManager.KickAccount? = withContext(Dispatchers.IO) {
        val raw = http.get("https://kick.com/api/v1/user", authenticated = true)
        val obj = json.parseToJsonElement(raw) as? JsonObject ?: return@withContext null
        val username = obj["username"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@withContext null
        val userId = obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val avatar = obj["profilepic"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: obj["profile_pic"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        KickAuthManager.KickAccount(userId = userId, username = username, avatarUrl = avatar)
    }

    suspend fun getFollowedChannels(): List<User> = withContext(Dispatchers.IO) {
        if (!authManager.isLoggedIn(context)) return@withContext emptyList()
        val results = mutableListOf<User>()
        var cursor: Long? = null
        var pages = 0
        while (pages < 10) {
            pages++
            val url = buildString {
                append("https://kick.com/api/v2/channels/followed")
                if (cursor != null) append("?cursor=$cursor")
            }
            val raw = runCatching { http.get(url, authenticated = true) }.getOrNull() ?: break
            val dto = runCatching { json.decodeFromString<KickFollowedResponseDto>(raw) }.getOrNull() ?: break
            if (dto.channels.isEmpty()) break
            for (ch in dto.channels) {
                val slug = ch.channelSlug?.takeIf { it.isNotBlank() } ?: continue
                val liveNow = ch.isLive == true
                results.add(
                    User(
                        id = (ch.channelId ?: ch.id)?.toString(),
                        login = slug,
                        name = ch.userUsername ?: slug,
                        profileImageURL = ch.profilePicture,
                        isLive = liveNow,
                        accountFollow = true,
                        liveGame = if (liveNow) ch.categoryName else null,
                        liveViewers = if (liveNow) ch.viewerCount else null,
                        broadcastTitle = if (liveNow) ch.sessionTitle else null,
                        platform = Platform.KICK,
                    )
                )
            }
            val next = dto.nextCursor
            if (next == null || next == cursor) break
            cursor = next
        }
        results
    }

    suspend fun getFollowedLiveStreams(localFollowLogins: List<String> = emptyList()): List<Stream> = withContext(Dispatchers.IO) {
        val resultMap = LinkedHashMap<String, Stream>()

        // 1. Account follows if logged in to Kick
        if (authManager.isLoggedIn(context)) {
            runCatching {
                val followed = getFollowedChannels().filter { it.isLive == true }
                for (u in followed) {
                    val slug = u.login ?: continue
                    val detailed = runCatching { getChannel(slug)?.liveStream }.getOrNull()
                    if (detailed != null) {
                        resultMap[slug.lowercase()] = detailed
                    } else {
                        resultMap[slug.lowercase()] = Stream(
                            id = u.id,
                            channelId = u.id,
                            channelLogin = slug,
                            channelName = u.name ?: slug,
                            channelImageURL = u.profileImageURL,
                            gameName = u.liveGame,
                            title = u.broadcastTitle,
                            viewerCount = u.liveViewers ?: 0,
                            platform = Platform.KICK,
                        )
                    }
                }
            }
        }

        // 2. Local Kick follows (works even without logging in!)
        for (login in localFollowLogins.distinctBy { it.lowercase() }) {
            val key = login.trim().lowercase()
            if (key.isEmpty() || resultMap.containsKey(key)) continue
            runCatching { getChannel(key)?.liveStream }.getOrNull()?.let { stream ->
                resultMap[key] = stream
            }
        }

        resultMap.values.sortedByDescending { it.viewerCount ?: 0 }
    }

    suspend fun getFollowedVideos(localFollowLogins: List<String> = emptyList()): List<Video> = withContext(Dispatchers.IO) {
        val slugs = LinkedHashSet<String>()
        if (authManager.isLoggedIn(context)) {
            runCatching { getFollowedChannels() }.getOrDefault(emptyList()).forEach { u ->
                u.login?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { slugs.add(it) }
            }
        }
        for (login in localFollowLogins) {
            login.trim().lowercase().takeIf { it.isNotEmpty() }?.let { slugs.add(it) }
        }
        if (slugs.isEmpty()) return@withContext emptyList()

        val videos = coroutineScope {
            slugs.take(20).map { slug ->
                async {
                    runCatching { getChannelVideos(slug).take(8) }.getOrDefault(emptyList())
                }
            }.flatMap { it.await() }
        }
        videos
            .distinctBy { it.uniqueKey }
            .sortedByDescending { it.createdAt ?: "" }
    }

    suspend fun followChannel(slug: String): Boolean = withContext(Dispatchers.IO) {
        if (!authManager.isLoggedIn(context)) return@withContext false
        runCatching {
            http.post("https://kick.com/api/v2/channels/${enc(slug.lowercase())}/follow", "{}")
            true
        }.getOrDefault(false)
    }

    suspend fun unfollowChannel(slug: String): Boolean = withContext(Dispatchers.IO) {
        if (!authManager.isLoggedIn(context)) return@withContext false
        runCatching {
            http.delete("https://kick.com/api/v2/channels/${enc(slug.lowercase())}/follow")
            true
        }.getOrDefault(false)
    }

    // =========================================================================
    // Chat: History, Emotes (Kick native + 7TV Kick), Send Message
    // =========================================================================

    suspend fun getChatHistory(channelId: String): List<KickParsedChatMessage> = withContext(Dispatchers.IO) {
        val clean = channelId.trim().takeIf { it.isNotEmpty() } ?: return@withContext emptyList()
        runCatching {
            val raw = http.get("https://kick.com/api/v2/channels/${enc(clean)}/messages")
            val root = json.parseToJsonElement(raw) as? JsonObject ?: return@runCatching emptyList()
            val data = root["data"] as? JsonObject ?: root
            val messages = data["messages"] as? JsonArray ?: return@runCatching emptyList()
            messages.mapNotNull { el ->
                (el as? JsonObject)?.let { parseChatMessageJsonObject(it) }
            }.reversed()
        }.getOrDefault(emptyList())
    }

    suspend fun getNativeEmotes(slug: String): List<Emote> = withContext(Dispatchers.IO) {
        val clean = slug.trim().lowercase().takeIf { it.isNotEmpty() } ?: return@withContext emptyList()
        runCatching {
            val raw = http.get("https://kick.com/emotes/${enc(clean)}")
            val groups = json.parseToJsonElement(raw) as? JsonArray ?: return@runCatching emptyList()
            val emotes = mutableListOf<Emote>()
            for (groupEl in groups) {
                val group = groupEl as? JsonObject ?: continue
                val list = group["emotes"] as? JsonArray ?: continue
                for (emoteEl in list) {
                    val obj = emoteEl as? JsonObject ?: continue
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: continue
                    val name = obj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: continue
                    val url = "https://files.kick.com/emotes/$id/fullsize"
                    emotes.add(
                        Emote(
                            name = name,
                            url1x = url,
                            url2x = url,
                            url3x = url,
                            url4x = url,
                            isAnimated = true,
                            source = Emote.CHANNEL_TWITCH,
                        )
                    )
                }
            }
            emotes
        }.getOrDefault(emptyList())
    }

    suspend fun get7tvKickEmotes(kickUserId: String): List<Emote> = withContext(Dispatchers.IO) {
        val clean = kickUserId.trim().takeIf { it.isNotEmpty() } ?: return@withContext emptyList()
        runCatching {
            val raw = http.get("https://7tv.io/v3/users/kick/${enc(clean)}")
            val root = json.parseToJsonElement(raw) as? JsonObject ?: return@runCatching emptyList()
            val emoteSet = root["emote_set"] as? JsonObject ?: return@runCatching emptyList()
            val emotesArr = emoteSet["emotes"] as? JsonArray ?: return@runCatching emptyList()
            emotesArr.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val data = obj["data"] as? JsonObject ?: return@mapNotNull null
                val host = data["host"] as? JsonObject ?: return@mapNotNull null
                val base = host["url"]?.jsonPrimitive?.contentOrNull?.let {
                    if (it.startsWith("//")) "https:$it" else it
                } ?: return@mapNotNull null
                val animated = data["animated"]?.jsonPrimitive?.booleanOrNull == true
                val flags = data["flags"]?.jsonPrimitive?.intOrNull ?: 0
                Emote(
                    name = name,
                    url1x = "$base/1x.webp",
                    url2x = "$base/2x.webp",
                    url3x = "$base/3x.webp",
                    url4x = "$base/4x.webp",
                    format = "webp",
                    isAnimated = animated,
                    isOverlayEmote = (flags and 1) != 0,
                    source = Emote.CHANNEL_STV,
                )
            }
        }.getOrDefault(emptyList())
    }

    suspend fun sendChatMessage(
        chatroomId: String,
        content: String,
        replyMessageId: String? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        if (!authManager.isLoggedIn(context)) return@withContext false
        val body = buildJsonObject {
            put("content", content)
            put("type", if (replyMessageId.isNullOrBlank()) "message" else "reply")
            if (!replyMessageId.isNullOrBlank()) {
                put("metadata", buildJsonObject {
                    put("original_message", buildJsonObject {
                        put("id", replyMessageId)
                    })
                })
            }
        }.toString()
        http.post("https://kick.com/api/v2/messages/send/${enc(chatroomId)}", body, authenticated = true)
        true
    }

    // =========================================================================
    // Mapping helpers
    // =========================================================================

    private fun KickLivestreamDto.toUiStream(): Stream? {
        val ch = channel
        val login = ch?.slug?.takeIf { it.isNotBlank() } ?: slug?.takeIf { it.isNotBlank() } ?: return null
        val displayName = ch?.user?.username?.takeIf { it.isNotBlank() }
            ?: ch?.username?.takeIf { it.isNotBlank() }
            ?: login
        val cat = categories?.firstOrNull()
        return Stream(
            id = id?.toString() ?: login,
            channelId = (ch?.id ?: channelId)?.toString(),
            channelLogin = login,
            channelName = displayName,
            channelImageURL = ch?.user?.bestAvatar(),
            gameId = cat?.id?.toString(),
            gameSlug = cat?.slug,
            gameName = cat?.name,
            title = sessionTitle,
            thumbnailURL = thumbnail?.bestUrl(),
            createdAt = KickApiHelper.normalizeTimestamp(createdAt ?: startTime),
            viewerCount = bestViewers(),
            tags = tags,
            language = KickApiHelper.normalizeLanguageCode(language),
            platform = Platform.KICK,
            kickPlaybackUrl = ch?.playbackUrl?.takeIf { it.isNotBlank() },
            kickChatroomId = ch?.chatroom?.id?.toString(),
        )
    }

    private fun KickWebLivestreamItemDto.toUiStream(): Stream? {
        val ch = channel
        val login = ch?.slug?.takeIf { it.isNotBlank() } ?: slug?.takeIf { it.isNotBlank() } ?: return null
        val displayName = ch?.user?.username?.takeIf { it.isNotBlank() }
            ?: ch?.username?.takeIf { it.isNotBlank() }
            ?: login
        val cat = category ?: categories?.firstOrNull()
        return Stream(
            id = id?.toString() ?: login,
            channelId = ch?.id?.toString(),
            channelLogin = login,
            channelName = displayName,
            channelImageURL = ch?.user?.bestAvatar(),
            gameId = cat?.id?.toString(),
            gameSlug = cat?.slug,
            gameName = cat?.name,
            title = title ?: sessionTitle,
            thumbnailURL = thumbnail?.bestUrl(),
            createdAt = KickApiHelper.normalizeTimestamp(createdAt),
            viewerCount = viewerCount ?: 0,
            tags = tags,
            language = KickApiHelper.normalizeLanguageCode(language),
            platform = Platform.KICK,
            kickPlaybackUrl = ch?.playbackUrl?.takeIf { it.isNotBlank() },
            kickChatroomId = ch?.chatroom?.id?.toString(),
        )
    }

    private fun KickCategoryDto.toUiGame(): Game? {
        val n = name?.takeIf { it.isNotBlank() } ?: return null
        val idStr = id?.toString()
        return Game(
            id = idStr,
            slug = slug,
            name = n,
            boxArtURL = banner?.bestUrl(),
            viewerCount = viewers,
            platform = Platform.KICK,
            kickId = idStr,
            kickSlug = slug,
            kickName = n,
            platforms = setOf(Platform.KICK),
        )
    }

    private fun KickChannelDetailDto.toChannelInfo(): ChannelInfo? {
        val slugVal = slug?.takeIf { it.isNotBlank() } ?: return null
        val chId = id?.toString() ?: return null
        val uId = (userId ?: user?.id)?.toString()
        val usernameVal = user?.username?.takeIf { it.isNotBlank() } ?: slugVal
        val avatar = user?.bestAvatar()
        val ls = livestream
        val isLiveNow = ls?.isLive == true
        val liveStream = if (ls != null && isLiveNow) {
            val cat = ls.categories?.firstOrNull()
            Stream(
                id = ls.id?.toString() ?: chId,
                channelId = chId,
                channelLogin = slugVal,
                channelName = usernameVal,
                channelImageURL = avatar,
                gameId = cat?.id?.toString(),
                gameSlug = cat?.slug,
                gameName = cat?.name,
                title = ls.sessionTitle,
                thumbnailURL = ls.thumbnail?.bestUrl(),
                createdAt = KickApiHelper.normalizeTimestamp(ls.createdAt ?: ls.startTime),
                viewerCount = ls.bestViewers(),
                tags = ls.tags,
                language = KickApiHelper.normalizeLanguageCode(ls.language),
                platform = Platform.KICK,
                kickPlaybackUrl = playbackUrl?.takeIf { it.isNotBlank() },
                kickChatroomId = chatroom?.id?.toString(),
            )
        } else null
        return ChannelInfo(
            channelId = chId,
            userId = uId,
            slug = slugVal,
            username = usernameVal,
            avatarUrl = avatar,
            bannerUrl = bannerImage?.bestUrl(),
            bio = user?.bio,
            followersCount = followersCount,
            isLive = isLiveNow,
            playbackUrl = playbackUrl?.takeIf { it.isNotBlank() },
            chatroomId = chatroom?.id?.toString(),
            liveStream = liveStream,
        )
    }

    private fun KickClipDto.toUiClip(defaultSlug: String?): Clip? {
        val clipId = id?.takeIf { it.isNotBlank() } ?: return null
        val chSlug = channel?.slug?.takeIf { it.isNotBlank() } ?: defaultSlug
        val chName = channel?.username?.takeIf { it.isNotBlank() } ?: chSlug
        return Clip(
            id = clipId,
            channelId = channel?.id?.toString(),
            channelLogin = chSlug,
            channelName = chName,
            channelImageURL = channel?.profilePicture,
            gameId = category?.id?.toString(),
            gameSlug = category?.slug,
            gameName = category?.name,
            title = title,
            thumbnailURL = thumbnailUrl,
            createdAt = KickApiHelper.normalizeTimestamp(createdAt),
            viewCount = views ?: viewCount,
            durationSeconds = duration,
            platform = Platform.KICK,
            kickClipUrl = clipUrl?.takeIf { it.isNotBlank() } ?: videoUrl?.takeIf { it.isNotBlank() },
        )
    }
}

/** Shared parser for Kick chat message JSON (used by both history API and Centrifugo real-time events). */
fun parseChatMessageJsonObject(obj: JsonObject): KickParsedChatMessage? {
    val id = obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
    val content = obj["content"]?.jsonPrimitive?.contentOrNull ?: ""
    val chatroomId = obj["chatroom_id"]?.jsonPrimitive?.contentOrNull ?: ""
    val createdAt = obj["created_at"]?.jsonPrimitive?.contentOrNull
    val sender = obj["sender"] as? JsonObject ?: return null
    val senderUsername = sender["username"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
    val senderSlug = sender["slug"]?.jsonPrimitive?.contentOrNull
    val senderId = sender["id"]?.jsonPrimitive?.contentOrNull
    val identity = sender["identity"] as? JsonObject
    val color = identity?.get("color")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    val badges = (identity?.get("badges") as? JsonArray).orEmpty().mapNotNull { bEl ->
        val bObj = bEl as? JsonObject ?: return@mapNotNull null
        val type = bObj["type"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        KickParsedBadge(
            type = type,
            text = bObj["text"]?.jsonPrimitive?.contentOrNull,
            count = bObj["count"]?.jsonPrimitive?.intOrNull,
        )
    }
    val metadata = obj["metadata"] as? JsonObject
    val origMsg = metadata?.get("original_message") as? JsonObject
    val origSender = metadata?.get("original_sender") as? JsonObject
    return KickParsedChatMessage(
        id = id,
        chatroomId = chatroomId,
        content = content,
        createdAt = createdAt,
        senderId = senderId,
        senderUsername = senderUsername,
        senderSlug = senderSlug,
        senderColor = color,
        badges = badges,
        replyMessageId = origMsg?.get("id")?.jsonPrimitive?.contentOrNull,
        replySenderUsername = origSender?.get("username")?.jsonPrimitive?.contentOrNull,
        replyContent = origMsg?.get("content")?.jsonPrimitive?.contentOrNull,
    )
}

private fun extractKickThumbnailUrl(el: kotlinx.serialization.json.JsonElement?): String? {
    fun cleanFirst(raw: String?): String? =
        raw?.substringBefore(',')?.trim()?.substringBefore(' ')?.trim()?.trimEnd(',')?.takeIf { it.startsWith("http") }

    return when (el) {
        is JsonPrimitive -> cleanFirst(el.contentOrNull)
        is JsonObject -> {
            cleanFirst(el["url"]?.jsonPrimitive?.contentOrNull)
                ?: cleanFirst(el["src"]?.jsonPrimitive?.contentOrNull)
                ?: cleanFirst(el["responsive"]?.jsonPrimitive?.contentOrNull)
                ?: cleanFirst(el["srcset"]?.jsonPrimitive?.contentOrNull)
        }
        else -> null
    }
}

/**
 * Tolerant parser for Kick's `/api/v2/channels/{slug}/videos` JSON.
 * Handles both array and `{ "data": [...] }` envelopes, string or object thumbnail fields,
 * nested `video` / `livestream` objects, ms/sec durations, and sorts newest first to match kick.com.
 */
fun parseChannelVideosJson(
    raw: String,
    slug: String,
    channelId: String? = null,
    channelName: String? = null,
    channelAvatar: String? = null,
    json: Json = Json { ignoreUnknownKeys = true; isLenient = true },
): List<Video> {
    val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
    val arr: JsonArray = when (root) {
        is JsonArray -> root
        is JsonObject -> (root["data"] as? JsonArray) ?: (root["videos"] as? JsonArray) ?: return emptyList()
        else -> return emptyList()
    }
    val parsed = arr.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val videoObj = obj["video"] as? JsonObject
        val livestreamObj = obj["livestream"] as? JsonObject

        val uuid = videoObj?.get("uuid")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: obj["uuid"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@mapNotNull null

        val categories = (obj["categories"] as? JsonArray) ?: (livestreamObj?.get("categories") as? JsonArray)
        val firstCat = categories?.firstOrNull() as? JsonObject
        val catObj = firstCat ?: (obj["category"] as? JsonObject)

        val rawDuration = obj["duration"]?.jsonPrimitive?.longOrNull
            ?: videoObj?.get("duration")?.jsonPrimitive?.longOrNull
        val durationSec = rawDuration?.let { d ->
            if (d > 86_400L * 10L) (d / 1000L).toInt() else d.toInt()
        }

        val thumb = extractKickThumbnailUrl(obj["thumbnail"])
            ?: extractKickThumbnailUrl(obj["thumbnail_url"])
            ?: extractKickThumbnailUrl(videoObj?.get("thumbnail"))
            ?: extractKickThumbnailUrl(videoObj?.get("thumbnail_url"))
            ?: extractKickThumbnailUrl(livestreamObj?.get("thumbnail"))

        val title = obj["session_title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: obj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: livestreamObj?.get("session_title")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

        val rawCreatedAt = videoObj?.get("created_at")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: obj["created_at"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: obj["start_time"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: livestreamObj?.get("created_at")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

        val views = obj["views"]?.jsonPrimitive?.intOrNull
            ?: videoObj?.get("views")?.jsonPrimitive?.intOrNull

        val source = obj["source"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: videoObj?.get("source")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

        Video(
            id = uuid,
            channelId = channelId,
            channelLogin = slug,
            channelName = channelName ?: slug,
            channelImageURL = channelAvatar,
            gameId = catObj?.get("id")?.jsonPrimitive?.contentOrNull,
            gameSlug = catObj?.get("slug")?.jsonPrimitive?.contentOrNull,
            gameName = catObj?.get("name")?.jsonPrimitive?.contentOrNull,
            title = title,
            thumbnailURL = thumb,
            createdAt = KickApiHelper.normalizeTimestamp(rawCreatedAt),
            viewCount = views,
            durationSeconds = durationSec,
            type = "archive",
            platform = Platform.KICK,
            kickPlaybackUrl = source,
        )
    }
    return parsed
        .distinctBy { it.uniqueKey }
        .sortedByDescending { it.createdAt ?: "" }
}

