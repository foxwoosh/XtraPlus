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

    @Test
    fun parsesPusherKickChatMessageFrame() = kotlinx.coroutines.runBlocking {
        var connected = false
        val received = mutableListOf<com.github.andreyasadchy.xtra.model.chat.ChatMessage>()
        val client = KickCentrifugoChatWebSocket(
            chatroomId = "4321",
            channelId = "1234",
            json = json,
            listener = object : KickCentrifugoChatWebSocket.Listener {
                override suspend fun onConnect() {
                    connected = true
                }

                override suspend fun onChatMessage(message: com.github.andreyasadchy.xtra.model.chat.ChatMessage) {
                    received.add(message)
                }
            },
        )
        client.handleFrame(null, """{"event":"pusher:connection_established","data":"{\"socket_id\":\"1.2\"}"}""")
        assertTrue(connected)

        val pusherFrame = """{"event":"App\\Events\\ChatMessageEvent","channel":"chatrooms.4321.v2","data":"{\"id\":\"p-1\",\"chatroom_id\":4321,\"content\":\"Yo Kick!\",\"sender\":{\"id\":9,\"username\":\"Tester\",\"slug\":\"tester\",\"identity\":{\"color\":\"#53FC18\",\"badges\":[]}}}"}"""
        client.handleFrame(null, pusherFrame)
        assertEquals(1, received.size)
        assertEquals("Tester", received[0].userName)
        assertEquals("Yo Kick!", received[0].message)
    }

    @Test
    fun thumbnailDtoHandlesResponsiveAndSrcsetCleanly() {
        val thumb1 = KickThumbnailDto(responsive = "https://images.kick.com/video_thumbnails/1/720.webp")
        assertEquals("https://images.kick.com/video_thumbnails/1/720.webp", thumb1.bestUrl())
        val thumb2 = KickThumbnailDto(srcset = "https://images.kick.com/video_thumbnails/2/1080.webp 1920w, https://images.kick.com/video_thumbnails/2/720.webp 1280w")
        assertEquals("https://images.kick.com/video_thumbnails/2/1080.webp", thumb2.bestUrl())

        assertEquals("just-chatting", com.github.andreyasadchy.xtra.platform.PlatformMerge.kickCategorySlugFor("Just Chatting", "just-chatting"))
        assertEquals("grand-theft-auto-v", com.github.andreyasadchy.xtra.platform.PlatformMerge.kickCategorySlugFor("GTA V", null))
        assertEquals("slots", com.github.andreyasadchy.xtra.platform.PlatformMerge.kickCategorySlugFor("Slots & Casino", null))
    }

    @Test
    fun parsesChannelVideosAcrossThumbnailShapesAndSortsNewestFirst() {
        val raw = """
            [
              {
                "id": 101,
                "session_title": "Older VOD",
                "duration": 7200000,
                "views": 1200,
                "created_at": "2026-12-01 18:00:00",
                "thumbnail": "https://images.kick.com/video_thumbnails/old/thumb.webp",
                "video": { "uuid": "uuid-old" }
              },
              {
                "id": 102,
                "session_title": "Newest VOD",
                "duration": 3600,
                "views": 4500,
                "created_at": "2026-12-05 20:00:00",
                "thumbnail": { "responsive": "https://images.kick.com/video_thumbnails/new/1080.webp 1080w, https://images.kick.com/video_thumbnails/new/720.webp 720w" },
                "video": { "uuid": "uuid-new" },
                "categories": [ { "id": 15, "name": "Just Chatting", "slug": "just-chatting" } ]
              }
            ]
        """.trimIndent()

        val videos = parseChannelVideosJson(raw, slug = "streamer", channelId = "55", channelName = "Streamer")
        assertEquals(2, videos.size)
        // Newest VOD first
        assertEquals("uuid-new", videos[0].id)
        assertEquals("https://images.kick.com/video_thumbnails/new/1080.webp", videos[0].thumbnail)
        assertEquals(3600, videos[0].durationSeconds)
        assertEquals("Just Chatting", videos[0].gameName)

        // Older VOD second (duration converted from ms -> sec)
        assertEquals("uuid-old", videos[1].id)
        assertEquals("https://images.kick.com/video_thumbnails/old/thumb.webp", videos[1].thumbnail)
        assertEquals(7200, videos[1].durationSeconds)
    }
}

