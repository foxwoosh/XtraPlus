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
}
