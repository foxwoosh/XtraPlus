package com.github.andreyasadchy.xtra.kick

import android.content.Context
import android.webkit.CookieManager
import androidx.core.content.edit
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.tokenPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URLDecoder

/**
 * Isolated Kick account manager.
 *
 * Strictly stores credentials under `kick_*` keys inside `tokenPrefs()`.
 * NEVER reads, modifies, or clears any Twitch token (`C.TOKEN`, `C.GQL_TOKEN*`, `C.USER_ID`, `C.USERNAME`)
 * or the TV Twitch multi-account vault (`TvAccounts`).
 */
class KickAuthManager {

    data class KickAccount(
        val userId: String?,
        val username: String,
        val avatarUrl: String?,
    )

    private val _account = MutableStateFlow<KickAccount?>(null)
    val account: StateFlow<KickAccount?> = _account.asStateFlow()

    fun refreshState(context: Context) {
        val prefs = context.applicationContext.tokenPrefs()
        val token = prefs.getString(C.KICK_ACCESS_TOKEN, null)?.takeIf { it.isNotBlank() }
        val username = prefs.getString(C.KICK_USER_LOGIN, null)?.takeIf { it.isNotBlank() }
        _account.value = if (token != null && username != null) {
            KickAccount(
                userId = prefs.getString(C.KICK_USER_ID, null)?.takeIf { it.isNotBlank() },
                username = username,
                avatarUrl = prefs.getString(C.KICK_USER_AVATAR, null)?.takeIf { it.isNotBlank() },
            )
        } else {
            null
        }
    }

    fun isLoggedIn(context: Context): Boolean {
        val prefs = context.applicationContext.tokenPrefs()
        return !prefs.getString(C.KICK_ACCESS_TOKEN, null).isNullOrBlank()
    }

    fun getUsername(context: Context): String? =
        context.applicationContext.tokenPrefs().getString(C.KICK_USER_LOGIN, null)?.takeIf { it.isNotBlank() }

    fun getUserId(context: Context): String? =
        context.applicationContext.tokenPrefs().getString(C.KICK_USER_ID, null)?.takeIf { it.isNotBlank() }

    fun getAvatarUrl(context: Context): String? =
        context.applicationContext.tokenPrefs().getString(C.KICK_USER_AVATAR, null)?.takeIf { it.isNotBlank() }

    fun getBearerToken(context: Context): String? =
        context.applicationContext.tokenPrefs().getString(C.KICK_ACCESS_TOKEN, null)?.takeIf { it.isNotBlank() }

    fun getStoredCookies(context: Context): String? =
        context.applicationContext.tokenPrefs().getString(C.KICK_SESSION_COOKIES, null)?.takeIf { it.isNotBlank() }

    fun saveSession(
        context: Context,
        accessToken: String,
        cookies: String?,
        userId: String?,
        username: String,
        avatarUrl: String?,
    ) {
        context.applicationContext.tokenPrefs().edit {
            putString(C.KICK_ACCESS_TOKEN, accessToken.trim())
            if (!cookies.isNullOrBlank()) {
                putString(C.KICK_SESSION_COOKIES, cookies)
            }
            if (!userId.isNullOrBlank()) putString(C.KICK_USER_ID, userId) else remove(C.KICK_USER_ID)
            putString(C.KICK_USER_LOGIN, username.trim())
            if (!avatarUrl.isNullOrBlank()) putString(C.KICK_USER_AVATAR, avatarUrl) else remove(C.KICK_USER_AVATAR)
        }
        _account.value = KickAccount(userId = userId, username = username.trim(), avatarUrl = avatarUrl)
    }

    fun logout(context: Context) {
        context.applicationContext.tokenPrefs().edit {
            remove(C.KICK_ACCESS_TOKEN)
            remove(C.KICK_SESSION_COOKIES)
            remove(C.KICK_USER_ID)
            remove(C.KICK_USER_LOGIN)
            remove(C.KICK_USER_AVATAR)
        }
        clearKickWebCookies()
        _account.value = null
    }

    /**
     * Clears only Kick cookies (both host-only and `.kick.com` wildcard Secure cookies) and Kick WebStorage.
     * Never calls `removeAllCookies()`, so Twitch WebView sessions stay 100% untouched.
     */
    fun clearKickWebCookies() {
        runCatching {
            val cm = CookieManager.getInstance()
            val kickDomains = listOf(
                "https://kick.com",
                "https://www.kick.com",
                "https://web.kick.com",
                "https://id.kick.com",
            )
            val knownCookieNames = mutableSetOf(
                "session_token",
                "kick_session",
                "XSRF-TOKEN",
                "remember_web",
                "__cf_bm",
            )
            for (domain in kickDomains) {
                val existing = cm.getCookie(domain) ?: continue
                existing.split(';').forEach { part ->
                    val name = part.substringBefore('=').trim()
                    if (name.isNotEmpty()) knownCookieNames.add(name)
                }
            }
            val epoch = "Thu, 01 Jan 1970 00:00:00 GMT"
            for (domain in kickDomains) {
                for (name in knownCookieNames) {
                    cm.setCookie(domain, "$name=; Expires=$epoch; Max-Age=0; Path=/")
                    cm.setCookie(domain, "$name=; Expires=$epoch; Max-Age=0; Path=/; Secure")
                    cm.setCookie(domain, "$name=; Domain=.kick.com; Expires=$epoch; Max-Age=0; Path=/")
                    cm.setCookie(domain, "$name=; Domain=.kick.com; Expires=$epoch; Max-Age=0; Path=/; Secure")
                }
            }
            cm.flush()
            android.webkit.WebStorage.getInstance().deleteOrigin("https://kick.com")
            android.webkit.WebStorage.getInstance().deleteOrigin("https://id.kick.com")
        }
    }

    companion object {
        /** Extracts the URL-decoded `session_token` value from a Kick cookie header, if present. */
        fun extractSessionTokenFromCookies(cookieHeader: String?): String? {
            if (cookieHeader.isNullOrBlank()) return null
            for (part in cookieHeader.split(';')) {
                val trimmed = part.trim()
                if (trimmed.startsWith("session_token=", ignoreCase = true)) {
                    val raw = trimmed.substringAfter('=').trim()
                    if (raw.isNotEmpty()) {
                        return runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
                    }
                }
            }
            return null
        }
    }
}
