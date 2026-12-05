package com.github.andreyasadchy.xtra.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.io.encoding.Base64

class CastUrlsTest {

    private val variant = "#EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=1920x1080,CODECS=\"avc1.64002A,mp4a.40.2\"\n" +
            "https://euc13.playlist.ttvnw.net/v1/playlist/abc.m3u8"

    private fun decode(dataUrl: String) =
        Base64.decode(dataUrl.removePrefix("data:application/x-mpegURL;base64,")).decodeToString()

    @Test
    fun smallPlaylistIsEncodedAsIs() {
        val playlist = "#EXTM3U\n#EXT-X-SESSION-DATA:DATA-ID=\"x\",VALUE=\"y\"\n$variant"
        val url = CastUrls.hlsDataUrl(playlist)!!
        assertTrue(url.startsWith("data:application/x-mpegURL;base64,"))
        assertEquals(playlist, decode(url))
    }

    @Test
    fun sessionDataIsDroppedWhenTooBig() {
        val sessionData = "#EXT-X-SESSION-DATA:DATA-ID=\"big\",VALUE=\"${"a".repeat(40_000)}\""
        val playlist = "#EXTM3U\n$sessionData\n$variant"
        val url = CastUrls.hlsDataUrl(playlist)
        assertNotNull(url)
        val decoded = decode(url!!)
        assertFalse(decoded.contains("SESSION-DATA"))
        assertTrue(decoded.contains("playlist.ttvnw.net"))
        assertTrue(url.length <= CastUrls.MAX_DATA_URL_LENGTH)
    }

    @Test
    fun hugePlaylistIsRefused() {
        val playlist = "#EXTM3U\n" + (1..2000).joinToString("\n") { variant }
        assertNull(CastUrls.hlsDataUrl(playlist))
    }
}
