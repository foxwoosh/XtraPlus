package com.github.andreyasadchy.xtra.platform

import com.github.andreyasadchy.xtra.model.ui.Game
import com.github.andreyasadchy.xtra.model.ui.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformMergeTest {

    @Test
    fun scopedKeyKeepsTwitchBackwardCompatibleAndNamespacesKick() {
        assertEquals("xqc", Platform.scopedKey(Platform.TWITCH, "xQc"))
        assertEquals("kick:xqc", Platform.scopedKey(Platform.KICK, "xQc"))

        assertEquals(Platform.TWITCH to "xqc", Platform.parseScopedKey("xQc"))
        assertEquals(Platform.KICK to "xqc", Platform.parseScopedKey("kick:xQc"))
    }

    @Test
    fun mergeStreamsKeepsSameUsernameAcrossPlatformsAndSortsByViewersAndFavorites() {
        val twitchStreams = listOf(
            Stream(id = "1", channelLogin = "xqc", channelName = "xQc", viewerCount = 25_000, platform = Platform.TWITCH),
            Stream(id = "2", channelLogin = "aminematue", channelName = "aminematue", viewerCount = 40_000, platform = Platform.TWITCH),
        )
        val kickStreams = listOf(
            Stream(id = "1", channelLogin = "xqc", channelName = "xQc", viewerCount = 52_000, platform = Platform.KICK),
            Stream(id = "9", channelLogin = "adinross", channelName = "AdinRoss", viewerCount = 30_000, platform = Platform.KICK),
        )

        val merged = PlatformMerge.mergeStreams(
            twitch = twitchStreams,
            kick = kickStreams,
            favoriteOrder = listOf("xqc"), // Twitch xqc favorited only
        )

        assertEquals(4, merged.size)
        // Twitch favorite first
        assertEquals(Platform.TWITCH, merged[0].platform)
        assertEquals("xqc", merged[0].channelLogin)
        // Remaining sorted by viewer count descending
        assertEquals(Platform.KICK, merged[1].platform)
        assertEquals("xqc", merged[1].channelLogin)
        assertEquals(52_000, merged[1].viewerCount)
        assertEquals("aminematue", merged[2].channelLogin)
        assertEquals("adinross", merged[3].channelLogin)
    }

    @Test
    fun mergeGamesMergesSharedCategoriesWithDualLogosAndPreservesSinglePlatformCategories() {
        val twitchGames = listOf(
            Game(id = "509658", slug = "just-chatting", name = "Just Chatting", viewerCount = 300_000, platform = Platform.TWITCH),
            Game(id = "32982", slug = "grand-theft-auto-v", name = "Grand Theft Auto V", viewerCount = 120_000, platform = Platform.TWITCH),
            Game(id = "21779", slug = "league-of-legends", name = "League of Legends", viewerCount = 95_000, platform = Platform.TWITCH),
        )
        val kickGames = listOf(
            Game(id = "15", slug = "just-chatting", name = "Just Chatting", viewerCount = 110_000, platform = Platform.KICK),
            Game(id = "22", slug = "gta-v", name = "GTA V", viewerCount = 45_000, platform = Platform.KICK),
            Game(id = "28", slug = "slots-casino", name = "Slots & Casino", viewerCount = 85_000, platform = Platform.KICK),
        )

        val merged = PlatformMerge.mergeGames(twitchGames, kickGames)

        assertEquals(4, merged.size)

        val jc = merged[0]
        assertEquals("Just Chatting", jc.name)
        assertTrue(jc.isDualPlatform)
        assertEquals(410_000, jc.viewerCount)
        assertEquals("509658", jc.id)
        assertEquals("just-chatting", jc.kickSlug)

        val gta = merged[1]
        assertEquals("Grand Theft Auto V", gta.name)
        assertTrue(gta.isDualPlatform)
        assertEquals(165_000, gta.viewerCount)
        assertEquals("gta-v", gta.kickSlug)

        val lol = merged[2]
        assertEquals("League of Legends", lol.name)
        assertFalse(lol.isDualPlatform)
        assertTrue(lol.hasTwitch)
        assertFalse(lol.hasKick)

        val slots = merged[3]
        assertEquals("Slots & Casino", slots.name)
        assertFalse(slots.isDualPlatform)
        assertTrue(slots.hasKick)
        assertFalse(slots.hasTwitch)
    }

    @Test
    fun platformStateForcesTwitchWhenKickDisabled() {
        PlatformState.resetForTest(kickEnabled = false, activePlatform = PlatformFilter.KICK)
        assertEquals(PlatformFilter.TWITCH, PlatformState.current)
        assertFalse(PlatformState.isKickUiVisible)
        assertFalse(PlatformState.shouldUseKickGreenTheme)

        PlatformState.resetForTest(kickEnabled = true, activePlatform = PlatformFilter.KICK, autoGreen = true)
        assertEquals(PlatformFilter.KICK, PlatformState.current)
        assertTrue(PlatformState.shouldUseKickGreenTheme)

        PlatformState.resetForTest(kickEnabled = true, activePlatform = PlatformFilter.KICK, autoGreen = false)
        assertFalse(PlatformState.shouldUseKickGreenTheme)

        PlatformState.resetForTest(kickEnabled = true, activePlatform = PlatformFilter.ALL)
        assertTrue(PlatformState.shouldShowPlatformBadges)
        assertFalse(PlatformState.shouldUseKickGreenTheme)
    }

    @Test
    fun mergedPagingSourcePreservesStrictMonotonicViewerOrderAcrossPages() = kotlinx.coroutines.runBlocking {
        class FakePagedSource(private val pages: List<List<Stream>>) : androidx.paging.PagingSource<Int, Stream>() {
            override fun getRefreshKey(state: androidx.paging.PagingState<Int, Stream>): Int? = null
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Stream> {
                val idx = params.key ?: 0
                val data = pages.getOrElse(idx) { emptyList() }
                val next = if (idx + 1 < pages.size) idx + 1 else null
                return LoadResult.Page(data = data, prevKey = if (idx > 0) idx - 1 else null, nextKey = next)
            }
        }

        val twitchPages = listOf(
            listOf(
                Stream(id = "t1", channelLogin = "t1", channelName = "T1", viewerCount = 50_000, platform = Platform.TWITCH),
                Stream(id = "t2", channelLogin = "t2", channelName = "T2", viewerCount = 10_000, platform = Platform.TWITCH),
            ),
            listOf(
                Stream(id = "t3", channelLogin = "t3", channelName = "T3", viewerCount = 5_000, platform = Platform.TWITCH),
                Stream(id = "t4", channelLogin = "t4", channelName = "T4", viewerCount = 2_000, platform = Platform.TWITCH),
            ),
        )
        val kickPages = listOf(
            listOf(
                Stream(id = "k1", channelLogin = "k1", channelName = "K1", viewerCount = 20_000, platform = Platform.KICK),
                Stream(id = "k2", channelLogin = "k2", channelName = "K2", viewerCount = 150, platform = Platform.KICK),
            ),
            listOf(
                Stream(id = "k3", channelLogin = "k3", channelName = "K3", viewerCount = 100, platform = Platform.KICK),
                Stream(id = "k4", channelLogin = "k4", channelName = "K4", viewerCount = 50, platform = Platform.KICK),
            ),
        )

        val mergedSource = com.github.andreyasadchy.xtra.repository.datasource.MergedPagingSource(
            twitchSource = FakePagedSource(twitchPages),
            kickSource = FakePagedSource(kickPages),
            merge = { t, k -> PlatformMerge.mergeStreams(t, k) },
            comparator = com.github.andreyasadchy.xtra.repository.datasource.MergedPagingSource.STREAM_VIEWERS_DESC,
            uniqueKey = { it.uniqueKey },
        )

        val page0 = mergedSource.load(
            androidx.paging.PagingSource.LoadParams.Refresh(key = null, loadSize = 10, placeholdersEnabled = false)
        ) as androidx.paging.PagingSource.LoadResult.Page
        val viewers = page0.data.map { it.viewerCount }
        assertEquals(listOf(50_000, 20_000, 10_000, 5_000, 2_000, 150, 100, 50), viewers)
    }
}

