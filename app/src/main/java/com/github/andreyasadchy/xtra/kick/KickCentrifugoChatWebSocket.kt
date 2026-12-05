package com.github.andreyasadchy.xtra.kick

import com.github.andreyasadchy.xtra.model.chat.Badge
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.model.chat.Reply
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Real-time Kick live chat client over Kick's public Pusher WebSocket using OkHttp's native
 * [OkHttpClient.newWebSocket] (so Pusher's immediate `pusher:connection_established` frame is never
 * lost in HTTP upgrade buffers), translating messages and inline Kick emotes (`[emote:id:name]`)
 * directly into standard XtraPlus [ChatMessage] items.
 */
class KickCentrifugoChatWebSocket(
    private val chatroomId: String,
    private val channelId: String?,
    private val json: Json,
    private val listener: Listener,
    private val baseOkHttpClient: OkHttpClient? = null,
) {
    interface Listener {
        suspend fun onConnect() {}
        suspend fun onChatMessage(message: ChatMessage) {}
        suspend fun onMessageDeleted(messageId: String) {}
        suspend fun onDisconnect(reason: String) {}
    }

    companion object {
        const val PUSHER_WS_URL =
            "wss://ws-us2.pusher.com/app/32cbd69e4b950bf97679?protocol=7&client=js&version=8.4.0-rc2&flash=false"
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

    @Volatile
    private var activeSocket: WebSocket? = null
    private var connectEmitted = false

    fun connect(scope: CoroutineScope): Job = scope.launch(Dispatchers.IO) {
        val wsClient = (baseOkHttpClient ?: OkHttpClient()).newBuilder()
            .pingInterval(25, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()

        var attempt = 0
        while (isActive && attempt < 30) {
            attempt++
            connectEmitted = false
            val request = Request.Builder()
                .url(PUSHER_WS_URL)
                .header("Origin", "https://kick.com")
                .header("User-Agent", KickHttpClient.USER_AGENT)
                .build()

            val disconnectReason = suspendCancellableCoroutine<String?> { cont ->
                var resumed = false
                fun finish(reason: String?) {
                    if (!resumed && cont.isActive) {
                        resumed = true
                        cont.resume(reason)
                    }
                }

                val ws = wsClient.newWebSocket(
                    request,
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            attempt = 0
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            scope.launch(Dispatchers.IO) {
                                for (line in text.split('\n')) {
                                    val trimmed = line.trim()
                                    if (trimmed.isEmpty()) continue
                                    if (trimmed == "{}") {
                                        webSocket.send("{}")
                                        continue
                                    }
                                    handleFrame(webSocket, trimmed)
                                }
                            }
                        }

                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                            webSocket.close(1000, null)
                            finish(reason.ifBlank { "Closed ($code)" })
                        }

                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                            finish(reason.ifBlank { "Closed ($code)" })
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            finish(t.message ?: response?.message ?: "Connection lost")
                        }
                    },
                )
                activeSocket = ws
                cont.invokeOnCancellation {
                    runCatching { ws.close(1000, "Cancelled") }
                    runCatching { ws.cancel() }
                    if (activeSocket === ws) activeSocket = null
                }
            }

            activeSocket = null
            if (!isActive) break
            if (!disconnectReason.isNullOrBlank() && connectEmitted) {
                listener.onDisconnect(disconnectReason)
            }
            val backoffMs = (1_500L * attempt.coerceAtMost(6))
            delay(backoffMs)
        }
    }

    suspend fun disconnect(job: Job?) = withContext(Dispatchers.IO) {
        job?.cancel()
        activeSocket?.let { ws ->
            runCatching { ws.close(1000, "Disconnected") }
            runCatching { ws.cancel() }
        }
        activeSocket = null
    }

    private fun subscribePusherChannels(ws: WebSocket) {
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
            ws.send(sub.toString())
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
                    ws?.send("""{"event":"pusher:pong","data":{}}""")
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
