package com.github.andreyasadchy.xtra.kick

import com.github.andreyasadchy.xtra.model.chat.Badge
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.model.chat.Reply
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import com.github.andreyasadchy.xtra.util.WebSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/**
 * Real-time Kick chat client over Kick's Centrifugo WebSocket (`realtime.us-east-1.platform.kick.com`),
 * with message parsing into standard XtraPlus [ChatMessage] objects including inline Kick native emotes
 * (`[emote:id:name]`) and replies.
 */
class KickCentrifugoChatWebSocket(
    private val chatroomId: String,
    private val channelId: String?,
    private val json: Json,
    private val listener: Listener,
) {
    interface Listener {
        suspend fun onConnect() {}
        suspend fun onChatMessage(message: ChatMessage) {}
        suspend fun onMessageDeleted(messageId: String) {}
        suspend fun onDisconnect(reason: String) {}
    }

    companion object {
        const val PUSHER_WS_URL = "wss://ws-us2.pusher.com/app/32cbd69e4b950bf97679?protocol=7&client=js&version=8.4.0-rc2&flash=false"
        const val CENTRIFUGO_WS_URL = PUSHER_WS_URL
        private val KICK_EMOTE_REGEX = Regex("""\[emote:(\d+):([^\]]+)\]""")

        /**
         * Converts a Kick chat message (from Pusher or history REST API) into XtraPlus's standard
         * [ChatMessage], transforming `[emote:12345:KEKW]` tokens into inline [TwitchEmote] spans pointing
         * directly to `https://files.kick.com/emotes/{id}/fullsize` so existing chat rendering works seamlessly.
         */
        fun toChatMessage(parsed: KickParsedChatMessage): ChatMessage {
            val emotes = mutableListOf<TwitchEmote>()
            val cleanText = StringBuilder()
            var lastIndex = 0
            for (match in KICK_EMOTE_REGEX.findAll(parsed.content)) {
                cleanText.append(parsed.content, lastIndex, match.range.first)
                val emoteId = match.groupValues[1]
                val emoteName = match.groupValues[2]
                val begin = cleanText.length
                cleanText.append(emoteName)
                val end = cleanText.length - 1
                val url = "https://files.kick.com/emotes/$emoteId/fullsize"
                emotes.add(
                    TwitchEmote(
                        id = "kick_$emoteId",
                        name = emoteName,
                        url1x = url,
                        url2x = url,
                        url3x = url,
                        url4x = url,
                        format = "webp",
                        isAnimated = true,
                        begin = begin,
                        end = end,
                    )
                )
                lastIndex = match.range.last + 1
            }
            cleanText.append(parsed.content, lastIndex, parsed.content.length)

            val reply = if (!parsed.replyMessageId.isNullOrBlank() && !parsed.replySenderUsername.isNullOrBlank()) {
                Reply(
                    threadParentId = parsed.replyMessageId,
                    userLogin = parsed.replySenderUsername.lowercase(),
                    userName = parsed.replySenderUsername,
                    message = parsed.replyContent.orEmpty(),
                )
            } else null

            val mappedBadges = parsed.badges.map { b ->
                Badge(setId = "kick_${b.type}", version = b.count?.toString() ?: "1")
            }.takeIf { it.isNotEmpty() }

            return ChatMessage(
                type = if (reply != null) ChatMessage.REPLY_MESSAGE else ChatMessage.USER_MESSAGE,
                id = parsed.id,
                userId = parsed.senderId,
                userLogin = parsed.senderSlug ?: parsed.senderUsername.lowercase(),
                userName = parsed.senderUsername,
                message = cleanText.toString(),
                color = parsed.senderColor ?: "#53FC18",
                emotes = emotes.takeIf { it.isNotEmpty() },
                badges = mappedBadges,
                reply = reply,
                timestamp = System.currentTimeMillis(),
                roomId = parsed.chatroomId,
            )
        }
    }

    private var webSocket: WebSocket? = null
    private val commandId = AtomicInteger(1)
    private var connectEmitted = false

    fun connect(scope: CoroutineScope): Job = scope.launch(Dispatchers.IO) {
        val ws = WebSocket(
            url = PUSHER_WS_URL,
            listener = WsListener(),
            headers = mapOf(
                "Origin" to "https://kick.com",
                "User-Agent" to KickHttpClient.USER_AGENT,
            ),
            sendPings = true,
        )
        ws.coroutineScope = scope
        webSocket = ws
        ws.start()
    }

    suspend fun disconnect(job: Job?) = withContext(Dispatchers.IO) {
        job?.cancel()
        webSocket?.disconnect()
        webSocket = null
    }

    private suspend fun subscribePusherChannels(ws: WebSocket) {
        val channels = buildList {
            add("chatrooms.$chatroomId.v2")
            add("chatroom_$chatroomId")
            channelId?.takeIf { it.isNotBlank() }?.let {
                add("channel.$it")
            }
        }
        for (ch in channels) {
            val sub = JSONObject().apply {
                put("event", "pusher:subscribe")
                put("data", JSONObject().apply {
                    put("auth", "")
                    put("channel", ch)
                })
            }
            ws.write(sub.toString())
        }
    }

    private inner class WsListener : WebSocket.Listener {
        override suspend fun onConnect(webSocket: WebSocket) {
            connectEmitted = false
        }

        override suspend fun onMessage(webSocket: WebSocket, message: String) {
            for (line in message.split('\n')) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                if (trimmed == "{}") {
                    webSocket.write("{}")
                    continue
                }
                handleFrame(webSocket, trimmed)
            }
        }

        override suspend fun onDisconnect(webSocket: WebSocket, message: String, fullMsg: String?) {
            listener.onDisconnect(message)
        }
    }

    internal suspend fun handleFrame(ws: WebSocket?, rawJson: String) {
        val root = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull() ?: return

        // 1. Pusher protocol frames (Kick's primary public chat WebSocket)
        val pusherEvent = root["event"]?.jsonPrimitive?.contentOrNull
        if (!pusherEvent.isNullOrBlank()) {
            when (pusherEvent) {
                "pusher:connection_established" -> {
                    if (!connectEmitted) {
                        connectEmitted = true
                        listener.onConnect()
                    }
                    if (ws != null) {
                        subscribePusherChannels(ws)
                    }
                    return
                }
                "pusher:ping" -> {
                    ws?.write("""{"event":"pusher:pong","data":{}}""")
                    return
                }
                "pusher:pong", "pusher_internal:subscription_succeeded" -> return
            }

            val dataElement = root["data"] ?: return
            val payloadObj: JsonObject = when (dataElement) {
                is JsonObject -> dataElement
                else -> runCatching {
                    json.parseToJsonElement(dataElement.jsonPrimitive.content).jsonObject
                }.getOrNull() ?: return
            }

            when {
                pusherEvent.contains("MessageDeleted", ignoreCase = true) -> {
                    val deletedId = (payloadObj["message"] as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull
                        ?: payloadObj["id"]?.jsonPrimitive?.contentOrNull
                    if (!deletedId.isNullOrBlank()) {
                        listener.onMessageDeleted(deletedId)
                    }
                }
                pusherEvent.contains("ChatMessage", ignoreCase = true) || payloadObj.containsKey("sender") -> {
                    val parsed = parseChatMessageJsonObject(payloadObj) ?: return
                    listener.onChatMessage(toChatMessage(parsed))
                }
            }
            return
        }

        // 2. Legacy Centrifugo fallback frames (kept for compatibility)
        if (root.containsKey("connect")) {
            if (!connectEmitted) {
                connectEmitted = true
                listener.onConnect()
            }
            if (ws != null) {
                subscribePusherChannels(ws)
            }
            return
        }

        val push = root["push"] as? JsonObject ?: return
        val pub = push["pub"] as? JsonObject ?: return
        val dataElement = pub["data"] ?: return
        val dataObj = when (dataElement) {
            is JsonObject -> dataElement
            else -> runCatching {
                json.parseToJsonElement(dataElement.jsonPrimitive.content).jsonObject
            }.getOrNull()
        } ?: return

        val eventName = dataObj["event"]?.jsonPrimitive?.contentOrNull
            ?: push["channel"]?.jsonPrimitive?.contentOrNull
            ?: ""

        val payloadObj: JsonObject = when (val inner = dataObj["data"]) {
            is JsonObject -> inner
            null -> dataObj
            else -> runCatching {
                json.parseToJsonElement(inner.jsonPrimitive.content).jsonObject
            }.getOrNull() ?: dataObj
        }

        when {
            eventName.contains("MessageDeleted", ignoreCase = true) -> {
                val deletedId = (payloadObj["message"] as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull
                    ?: payloadObj["id"]?.jsonPrimitive?.contentOrNull
                if (!deletedId.isNullOrBlank()) {
                    listener.onMessageDeleted(deletedId)
                }
            }
            eventName.contains("ChatMessage", ignoreCase = true) || payloadObj.containsKey("sender") -> {
                val parsed = parseChatMessageJsonObject(payloadObj) ?: return
                listener.onChatMessage(toChatMessage(parsed))
            }
        }
    }
}
