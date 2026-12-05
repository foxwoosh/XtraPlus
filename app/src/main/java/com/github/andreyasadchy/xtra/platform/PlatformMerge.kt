package com.github.andreyasadchy.xtra.platform

import com.github.andreyasadchy.xtra.model.ui.Clip
import com.github.andreyasadchy.xtra.model.ui.Game
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.model.ui.User
import com.github.andreyasadchy.xtra.model.ui.Video

/**
 * Pure, deterministic multi-platform merge logic for "All" (Tous) mode.
 *
 * - Streams: deduplicates by `(platform, login/id)`, preserves favorite ordering, sorts by viewerCount desc.
 * - Categories (Games): normalizes & matches shared categories across Twitch and Kick (e.g. Just Chatting,
 *   GTA V, Valorant, CS2, Slots & Casino), sums viewers, sets `platforms = setOf(TWITCH, KICK)`, and keeps
 *   both Twitch (`id`/`slug`) and Kick (`kickId`/`kickSlug`) identifiers so opening the category loads both.
 * - Videos, Clips, Channels: merges without cross-platform collisions.
 */
object PlatformMerge {

    private val NON_ALNUM = Regex("[^a-z0-9]+")

    /** Known cross-platform category name/slug aliases mapped to a canonical key. */
    private val CATEGORY_ALIASES = mapOf(
        "just chatting" to "just-chatting",
        "just-chatting" to "just-chatting",
        "gta v" to "grand-theft-auto-v",
        "gta 5" to "grand-theft-auto-v",
        "gtav" to "grand-theft-auto-v",
        "gta-v" to "grand-theft-auto-v",
        "grand theft auto v" to "grand-theft-auto-v",
        "grand-theft-auto-v" to "grand-theft-auto-v",
        "grand theft auto 5" to "grand-theft-auto-v",
        "grand theft auto rp" to "grand-theft-auto-v",
        "cs2" to "counter-strike-2",
        "cs 2" to "counter-strike-2",
        "counter strike 2" to "counter-strike-2",
        "counter-strike 2" to "counter-strike-2",
        "counter-strike" to "counter-strike-2",
        "counter strike" to "counter-strike-2",
        "csgo" to "counter-strike-2",
        "lol" to "league-of-legends",
        "league of legends" to "league-of-legends",
        "league-of-legends" to "league-of-legends",
        "cod warzone" to "call-of-duty-warzone",
        "call of duty warzone" to "call-of-duty-warzone",
        "call-of-duty-warzone" to "call-of-duty-warzone",
        "warzone" to "call-of-duty-warzone",
        "ea sports fc 25" to "ea-sports-fc-25",
        "fc 25" to "ea-sports-fc-25",
        "ea sports fc 26" to "ea-sports-fc-26",
        "fc 26" to "ea-sports-fc-26",
        "slots casino" to "slots-casino",
        "slots & casino" to "slots-casino",
        "slots-and-casino" to "slots-casino",
        "irl" to "irl",
        "music" to "music",
        "fortnite" to "fortnite",
        "valorant" to "valorant",
        "minecraft" to "minecraft",
        "world of warcraft" to "world-of-warcraft",
        "dota 2" to "dota-2",
        "apex legends" to "apex-legends",
        "rocket league" to "rocket-league",
        "rust" to "rust",
        "escape from tarkov" to "escape-from-tarkov",
        "overwatch 2" to "overwatch-2",
        "dead by daylight" to "dead-by-daylight",
        "elden ring" to "elden-ring",
        "roblox" to "roblox",
        "marvel rivals" to "marvel-rivals",
        "hearthstone" to "hearthstone",
        "teamfight tactics" to "teamfight-tactics",
        "tft" to "teamfight-tactics",
    )

    fun canonicalCategoryKey(name: String?, slug: String? = null): String {
        val cleanedName = name?.trim()?.lowercase()?.replace("&", " ")?.replace(NON_ALNUM, " ")?.trim().orEmpty()
        if (cleanedName.isNotEmpty()) {
            CATEGORY_ALIASES[cleanedName]?.let { return it }
            val dashed = cleanedName.replace(' ', '-')
            CATEGORY_ALIASES[dashed]?.let { return it }
            return dashed
        }
        val cleanedSlug = slug?.trim()?.lowercase()?.replace(NON_ALNUM, "-")?.trim('-').orEmpty()
        if (cleanedSlug.isNotEmpty()) {
            CATEGORY_ALIASES[cleanedSlug]?.let { return it }
            return cleanedSlug
        }
        return ""
    }

    /** Maps a Twitch/display category name or slug to Kick's subcategory slug. */
    fun kickCategorySlugFor(name: String?, slug: String? = null): String? {
        val key = canonicalCategoryKey(name, slug)
        if (key.isEmpty()) return null
        return when (key) {
            "slots-casino" -> "slots"
            else -> key
        }
    }

    fun mergeStreams(
        twitch: List<Stream>,
        kick: List<Stream>,
        favoriteOrder: List<String> = emptyList(),
        ascendingViewers: Boolean = false,
    ): List<Stream> {
        val seen = LinkedHashSet<String>(twitch.size + kick.size)
        val combined = ArrayList<Stream>(twitch.size + kick.size)
        for (s in twitch) {
            if (seen.add(s.uniqueKey)) combined.add(s)
        }
        for (s in kick) {
            if (seen.add(s.uniqueKey)) combined.add(s)
        }
        val favMap = if (favoriteOrder.isEmpty()) emptyMap() else {
            favoriteOrder.mapIndexed { idx, raw -> raw.trim().lowercase() to idx }.toMap()
        }
        val comparator = Comparator<Stream> { a, b ->
            if (favMap.isNotEmpty()) {
                val fa = favoriteRank(a, favMap)
                val fb = favoriteRank(b, favMap)
                if (fa != fb) return@Comparator fa.compareTo(fb)
            }
            val va = a.viewerCount ?: 0
            val vb = b.viewerCount ?: 0
            val viewerCmp = if (ascendingViewers) va.compareTo(vb) else vb.compareTo(va)
            if (viewerCmp != 0) return@Comparator viewerCmp
            (a.channelLogin ?: "").compareTo(b.channelLogin ?: "", ignoreCase = true)
        }
        return combined.sortedWith(comparator)
    }

    private fun favoriteRank(stream: Stream, favMap: Map<String, Int>): Int {
        val login = stream.channelLogin?.lowercase() ?: return Int.MAX_VALUE
        val scoped = Platform.scopedKey(stream.platform, login)
        return favMap[scoped]
            ?: if (stream.platform == Platform.TWITCH) favMap[login] ?: Int.MAX_VALUE else Int.MAX_VALUE
    }

    fun mergeGames(
        twitch: List<Game>,
        kick: List<Game>,
        ascendingViewers: Boolean = false,
    ): List<Game> {
        val byKey = LinkedHashMap<String, Game>(twitch.size + kick.size)
        for (g in twitch) {
            val key = canonicalCategoryKey(g.name, g.slug).ifEmpty { g.uniqueKey }
            if (!byKey.containsKey(key)) {
                byKey[key] = Game(
                    id = g.id,
                    slug = g.slug,
                    name = g.name,
                    boxArtURL = g.boxArtURL,
                    viewerCount = g.viewerCount,
                    broadcasterCount = g.broadcasterCount,
                    followerCount = g.followerCount,
                    tags = g.tags,
                    vodPosition = g.vodPosition,
                    vodDuration = g.vodDuration,
                    accountFollow = g.accountFollow,
                    localFollow = g.localFollow,
                    platform = Platform.TWITCH,
                    platforms = setOf(Platform.TWITCH),
                )
            }
        }
        for (kg in kick) {
            val key = canonicalCategoryKey(kg.name, kg.slug).ifEmpty { kg.uniqueKey }
            val existing = byKey[key]
            if (existing != null && existing.hasTwitch) {
                val mergedViewers = (existing.viewerCount ?: 0) + (kg.viewerCount ?: 0)
                val mergedBroadcasters = if (existing.broadcasterCount != null || kg.broadcasterCount != null) {
                    (existing.broadcasterCount ?: 0) + (kg.broadcasterCount ?: 0)
                } else null
                byKey[key] = Game(
                    id = existing.id,
                    slug = existing.slug,
                    name = existing.name ?: kg.name,
                    boxArtURL = existing.boxArtURL ?: kg.boxArtURL,
                    viewerCount = mergedViewers,
                    broadcasterCount = mergedBroadcasters,
                    followerCount = existing.followerCount ?: kg.followerCount,
                    tags = existing.tags ?: kg.tags,
                    vodPosition = existing.vodPosition,
                    vodDuration = existing.vodDuration,
                    accountFollow = existing.accountFollow || kg.accountFollow,
                    localFollow = existing.localFollow || kg.localFollow,
                    platform = Platform.TWITCH,
                    kickId = kg.kickId ?: kg.id,
                    kickSlug = kg.kickSlug ?: kg.slug,
                    kickName = kg.kickName ?: kg.name,
                    platforms = setOf(Platform.TWITCH, Platform.KICK),
                )
            } else if (existing == null) {
                byKey[key] = Game(
                    id = kg.id,
                    slug = kg.slug,
                    name = kg.name,
                    boxArtURL = kg.boxArtURL,
                    viewerCount = kg.viewerCount,
                    broadcasterCount = kg.broadcasterCount,
                    followerCount = kg.followerCount,
                    tags = kg.tags,
                    vodPosition = kg.vodPosition,
                    vodDuration = kg.vodDuration,
                    accountFollow = kg.accountFollow,
                    localFollow = kg.localFollow,
                    platform = Platform.KICK,
                    kickId = kg.kickId ?: kg.id,
                    kickSlug = kg.kickSlug ?: kg.slug,
                    kickName = kg.kickName ?: kg.name,
                    platforms = setOf(Platform.KICK),
                )
            }
        }
        val comparator = Comparator<Game> { a, b ->
            val va = a.viewerCount ?: 0
            val vb = b.viewerCount ?: 0
            val cmp = if (ascendingViewers) va.compareTo(vb) else vb.compareTo(va)
            if (cmp != 0) cmp else (a.name ?: "").compareTo(b.name ?: "", ignoreCase = true)
        }
        return byKey.values.sortedWith(comparator)
    }

    fun mergeVideos(twitch: List<Video>, kick: List<Video>, byViews: Boolean = false): List<Video> {
        val seen = LinkedHashSet<String>(twitch.size + kick.size)
        val combined = ArrayList<Video>(twitch.size + kick.size)
        for (v in twitch) if (seen.add(v.uniqueKey)) combined.add(v)
        for (v in kick) if (seen.add(v.uniqueKey)) combined.add(v)
        return if (byViews) {
            combined.sortedByDescending { it.viewCount ?: 0 }
        } else {
            combined.sortedByDescending { it.createdAt ?: "" }
        }
    }

    fun mergeClips(twitch: List<Clip>, kick: List<Clip>, byRecent: Boolean = false): List<Clip> {
        val seen = LinkedHashSet<String>(twitch.size + kick.size)
        val combined = ArrayList<Clip>(twitch.size + kick.size)
        for (c in twitch) if (seen.add(c.uniqueKey)) combined.add(c)
        for (c in kick) if (seen.add(c.uniqueKey)) combined.add(c)
        return if (byRecent) {
            combined.sortedByDescending { it.createdAt ?: "" }
        } else {
            combined.sortedByDescending { it.viewCount ?: 0 }
        }
    }

    fun mergeUsers(twitch: List<User>, kick: List<User>): List<User> {
        val seen = LinkedHashSet<String>(twitch.size + kick.size)
        val combined = ArrayList<User>(twitch.size + kick.size)
        for (u in twitch) if (seen.add(u.uniqueKey)) combined.add(u)
        for (u in kick) if (seen.add(u.uniqueKey)) combined.add(u)
        return combined.sortedWith(
            compareByDescending<User> { it.isLive == true }
                .thenByDescending { it.liveViewers ?: 0 }
                .thenByDescending { it.followerCount ?: 0 }
                .thenBy { it.name ?: it.login ?: "" }
        )
    }
}
