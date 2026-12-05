package com.github.andreyasadchy.xtra.kick

import android.content.Context
import android.webkit.CookieManager
import com.github.andreyasadchy.xtra.util.NetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.chromium.net.CronetEngine
import org.chromium.net.apihelpers.UploadDataProviders
import java.io.IOException
import java.net.URLDecoder
import java.util.concurrent.ExecutorService

/**
 * Isolated HTTP transport for Kick endpoints (`kick.com`, `web.kick.com`, `search.kick.com`, `api.kick.com`).
 *
 * Uses Cronet (Chromium TLS/HTTP2-3 stack already shipped by XtraPlus) first to avoid Cloudflare false
 * positives on Android, with clean fallback to OkHttp. Automatically attaches Kick web session cookies,
 * Bearer token, and X-XSRF-TOKEN when calling authenticated Kick endpoints.
 */
class KickHttpClient(
    private val context: Context,
    private val cronetEngine: Lazy<CronetEngine?>,
    private val cronetExecutor: ExecutorService,
    private val okHttpClient: OkHttpClient,
    private val authManager: KickAuthManager,
) {

    class KickHttpException(val statusCode: Int, val url: String, body: String?) :
        IOException("Kick HTTP $statusCode for $url: ${body?.take(200)}")

    companion object {
        private const val CHROME_MAJOR = "145"
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$CHROME_MAJOR.0.0.0 Mobile Safari/537.36"
        private const val SEC_CH_UA =
            "\"Chromium\";v=\"$CHROME_MAJOR\", \"Not=A?Brand\";v=\"24\", \"Google Chrome\";v=\"$CHROME_MAJOR\""
        private const val REQUEST_TIMEOUT_MS = 15_000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }

    suspend fun get(
        url: String,
        authenticated: Boolean = false,
        extraHeaders: Map<String, String> = emptyMap(),
    ): String = request("GET", url, body = null, authenticated = authenticated, extraHeaders = extraHeaders)

    suspend fun post(
        url: String,
        jsonBody: String = "{}",
        authenticated: Boolean = true,
        extraHeaders: Map<String, String> = emptyMap(),
    ): String = request("POST", url, body = jsonBody, authenticated = authenticated, extraHeaders = extraHeaders)

    suspend fun delete(
        url: String,
        authenticated: Boolean = true,
        extraHeaders: Map<String, String> = emptyMap(),
    ): String = request("DELETE", url, body = null, authenticated = authenticated, extraHeaders = extraHeaders)

    suspend fun request(
        method: String,
        url: String,
        body: String? = null,
        authenticated: Boolean = false,
        extraHeaders: Map<String, String> = emptyMap(),
    ): String = withContext(Dispatchers.IO) {
        val headers = buildHeaders(url, authenticated, extraHeaders, hasJsonBody = body != null)
        val cronet = runCatching { cronetEngine.value }.getOrNull()
        val (statusCode, responseBody, setCookies) = if (cronet != null) {
            try {
                executeCronet(cronet, method, url, headers, body)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                executeOkHttp(method, url, headers, body)
            }
        } else {
            executeOkHttp(method, url, headers, body)
        }

        if (setCookies.isNotEmpty() && (url.contains("kick.com"))) {
            persistResponseCookies(url, setCookies)
        }

        if (statusCode !in 200..299) {
            throw KickHttpException(statusCode, url, responseBody)
        }
        responseBody
    }

    private fun buildHeaders(
        url: String,
        authenticated: Boolean,
        extraHeaders: Map<String, String>,
        hasJsonBody: Boolean,
    ): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        map["User-Agent"] = USER_AGENT
        map["Accept"] = "application/json, text/plain, */*"
        map["Accept-Language"] = "en-US,en;q=0.9"
        map["sec-ch-ua"] = SEC_CH_UA
        map["sec-ch-ua-mobile"] = "?1"
        map["sec-ch-ua-platform"] = "\"Android\""
        if (url.contains("kick.com")) {
            map["Origin"] = "https://kick.com"
            map["Referer"] = "https://kick.com/"
            map["x-app-platform"] = "web"
        }
        if (hasJsonBody) {
            map["Content-Type"] = "application/json"
        }

        val cookies = getMergedCookieHeader()
        if (!cookies.isNullOrBlank()) {
            map["Cookie"] = cookies
            extractCookieValue(cookies, "XSRF-TOKEN")?.let { xsrf ->
                val decoded = runCatching { URLDecoder.decode(xsrf, "UTF-8") }.getOrDefault(xsrf)
                if (decoded.isNotBlank()) {
                    map["X-XSRF-TOKEN"] = decoded
                }
            }
        }

        if (authenticated || !cookies.isNullOrBlank()) {
            val token = authManager.getBearerToken(context)
                ?: cookies?.let { extractCookieValue(it, "session_token") }?.let {
                    runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it)
                }
            if (!token.isNullOrBlank()) {
                val bearer = if (token.startsWith("Bearer ", ignoreCase = true)) token else "Bearer $token"
                map["Authorization"] = bearer
            }
        }

        map.putAll(extraHeaders)
        return map
    }

    private fun getMergedCookieHeader(): String? {
        val fromWebView = runCatching {
            val cm = CookieManager.getInstance()
            listOfNotNull(
                cm.getCookie("https://kick.com"),
                cm.getCookie("https://web.kick.com"),
            ).filter { it.isNotBlank() }.joinToString("; ")
        }.getOrNull()?.takeIf { it.isNotBlank() }

        val stored = authManager.getStoredCookies(context)?.takeIf { it.isNotBlank() }
        return when {
            fromWebView != null && stored != null -> mergeCookieStrings(stored, fromWebView)
            fromWebView != null -> fromWebView
            else -> stored
        }
    }

    private fun mergeCookieStrings(base: String, override: String): String {
        val map = LinkedHashMap<String, String>()
        for (part in base.split(';')) {
            val idx = part.indexOf('=')
            if (idx > 0) map[part.substring(0, idx).trim()] = part.substring(idx + 1).trim()
        }
        for (part in override.split(';')) {
            val idx = part.indexOf('=')
            if (idx > 0) map[part.substring(0, idx).trim()] = part.substring(idx + 1).trim()
        }
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun extractCookieValue(cookieHeader: String, name: String): String? {
        for (part in cookieHeader.split(';')) {
            val trimmed = part.trim()
            if (trimmed.startsWith("$name=", ignoreCase = true)) {
                return trimmed.substring(name.length + 1).trim().takeIf { it.isNotEmpty() }
            }
        }
        return null
    }

    private fun persistResponseCookies(url: String, setCookies: List<String>) {
        runCatching {
            val cm = CookieManager.getInstance()
            for (cookie in setCookies) {
                cm.setCookie(url, cookie)
            }
            cm.flush()
        }
    }

    private suspend fun executeCronet(
        engine: CronetEngine,
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
    ): Triple<Int, String, List<String>> = withTimeout(REQUEST_TIMEOUT_MS) {
        val response = suspendCancellableCoroutine<NetworkUtils.CronetResponse> { continuation ->
            val timeout = NetworkUtils.CronetTimeout()
            val reqBuilder = engine.newUrlRequestBuilder(
                url,
                NetworkUtils.ByteArrayCronetCallback(continuation, timeout),
                cronetExecutor,
            ).apply {
                setHttpMethod(method)
                headers.forEach { (k, v) -> addHeader(k, v) }
                if (body != null) {
                    setUploadDataProvider(UploadDataProviders.create(body.toByteArray(Charsets.UTF_8)), cronetExecutor)
                }
            }
            val request = reqBuilder.build()
            timeout.start(request, continuation)
            request.start()
            continuation.invokeOnCancellation {
                request.cancel()
                timeout.stop()
            }
        }
        val setCookies = response.info.allHeadersAsList
            .filter { it.key.equals("set-cookie", ignoreCase = true) }
            .map { it.value }
        Triple(response.info.httpStatusCode, String(response.body, Charsets.UTF_8), setCookies)
    }

    private fun executeOkHttp(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
    ): Triple<Int, String, List<String>> {
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) -> builder.header(k, v) }
        when (method.uppercase()) {
            "POST" -> builder.post((body ?: "{}").toRequestBody(JSON_MEDIA_TYPE))
            "DELETE" -> if (body != null) builder.delete(body.toRequestBody(JSON_MEDIA_TYPE)) else builder.delete()
            else -> builder.get()
        }
        okHttpClient.newCall(builder.build()).execute().use { response ->
            val text = response.body.string()
            val setCookies = response.headers("Set-Cookie")
            return Triple(response.code, text, setCookies)
        }
    }
}
