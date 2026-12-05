package com.github.andreyasadchy.xtra.kick

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KickParsingTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun apiHelperNormalizesTimestampsAndLanguages() {
        assertEquals("2026-12-05T14:30:00Z", KickApiHelper.normalizeTimestamp("2026-12-05 14:30:00"))
        assertEquals("2026-12-05T14:30:00Z", KickApiHelper.normalizeTimestamp("2026-12-05T14:30:00Z"))
        assertNull(KickApiHelper.normalizeTimestamp("null"))

        assertEquals("fr", KickApiHelper.normalizeLanguageCode("French"))
        assertEquals("en", KickApiHelper.normalizeLanguageCode("English"))
        assertEquals("French", KickApiHelper.toKickLanguageQuery("fr"))
        assertEquals("English", KickApiHelper.toKickLanguageQuery("en-US"))
    }

    @Test
    fun parsesKickChatMessageWithInlineEmotesBadgesAndReply() {
        val raw = """
            {
              "id": "msg-42",
              "chatroom_id": "1001",
              "content": "Salut [emote:37226:KEKW] gg [emote:999:PogU]!",
              "created_at": "2026-12-05T12:00:00Z",
              "sender": {
                "id": 77,
                "username": "RazeN",
                "slug": "razen",
                "identity": {
                  "color": "#53FC18",
                  "badges": [
                    { "type": "moderator", "text": "Moderator" },
                    { "type": "subscriber", "text": "Subscriber", "count": 6 }
                  ]
                }
              },
              "metadata": {
                "original_message": { "id": "msg-10", "content": "yo" },
                "original_sender": { "username": "Alice" }
              }
            }
        """.trimIndent()

        val obj = json.parseToJsonElement(raw).jsonObject
        val parsed = parseChatMessageJsonObject(obj)
        assertNotNull(parsed)
        parsed!!

        val chatMsg = KickCentrifugoChatWebSocket.toChatMessage(parsed)
        assertEquals("msg-42", chatMsg.id)
        assertEquals("RazeN", chatMsg.userName)
        assertEquals("#53FC18", chatMsg.color)
        assertEquals("Salut KEKW gg PogU!", chatMsg.message)
        assertEquals(2, chatMsg.emotes?.size)
        assertEquals("https://files.kick.com/emotes/37226/fullsize", chatMsg.emotes?.get(0)?.url1x)
        assertEquals(6, chatMsg.emotes?.get(0)?.begin)
        assertEquals(9, chatMsg.emotes?.get(0)?.end)
        assertEquals("Alice", chatMsg.reply?.userName)
        assertEquals(2, chatMsg.badges?.size)
    }

    @Test
    fun extractsDecodedSessionTokenFromCookieHeader() {
        val cookies = "XSRF-TOKEN=abc; session_token=12345%7CtokenSecretValue; theme=dark"
        assertEquals("12345|tokenSecretValue", KickAuthManager.extractSessionTokenFromCookies(cookies))
        assertNull(KickAuthManager.extractSessionTokenFromCookies("theme=dark"))
    }

    @Test
    fun deserializesKickChannelDetailDtoSafely() {
        val raw = """
            {
              "id": 1234,
              "user_id": 5678,
              "slug": "xqc",
              "playback_url": "https://fa723fc1b171.us-west-2.playback.live-video.net/api/video/v1/stream.m3u8",
              "followers_count": 900000,
              "user": { "id": 5678, "username": "xQc", "profile_pic": "https://files.kick.com/images/user/5678/profile.webp" },
              "chatroom": { "id": 4321 },
              "livestream": {
                "id": 9999,
                "session_title": "Live on Kick!",
                "is_live": true,
                "viewer_count": 48000,
                "language": "English",
                "created_at": "2026-12-05 10:00:00",
                "thumbnail": { "url": "https://images.kick.com/video_thumbnails/abc.webp" },
                "categories": [ { "id": 15, "name": "Just Chatting", "slug": "just-chatting" } ]
              }
            }
        """.trimIndent()
        val dto = json.decodeFromString<KickChannelDetailDto>(raw)
        assertEquals("xqc", dto.slug)
        assertEquals(4321L, dto.chatroom?.id)
        assertTrue(dto.livestream?.isLive == true)
        assertEquals(48000, dto.livestream?.bestViewers())
    }
}
