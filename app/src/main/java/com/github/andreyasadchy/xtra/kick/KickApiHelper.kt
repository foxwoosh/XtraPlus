package com.github.andreyasadchy.xtra.kick

import kotlin.math.abs

/**
 * URL and formatting helpers strictly scoped to Kick entities.
 * Never alters Twitch URLs or TwitchApiHelper behavior.
 */
object KickApiHelper {

    private val DIMENSION_PATTERN = Regex("""-\d+x\d+\.""")

    fun getStreamThumbnail(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val trimmed = url.trim()
        if (trimmed.startsWith("https://files.kick.com/images/default-thumbnail")) return trimmed
        return trimmed
            .replace("{width}", "640")
            .replace("{height}", "360")
            .replace("%{width}", "640")
            .replace("%{height}", "360")
    }

    fun getVideoThumbnail(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val trimmed = url.trim()
        return trimmed
            .replace("{width}", "640")
            .replace("{height}", "360")
            .replace("%{width}", "640")
            .replace("%{height}", "360")
    }

    fun getClipThumbnail(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return url.trim().replace(DIMENSION_PATTERN, ".")
    }

    fun getGameBoxArt(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val trimmed = url.trim()
        if (trimmed.startsWith("https://kick.com/img/")) return trimmed
        return trimmed
            .replace("{width}", "285")
            .replace("{height}", "380")
            .replace("%{width}", "285")
            .replace("%{height}", "380")
    }

    fun getProfileImage(url: String?, userId: String? = null, login: String? = null): String? {
        val trimmed = url?.trim()
        if (!trimmed.isNullOrBlank() && trimmed != "null") {
            return trimmed
                .replace("{width}", "300")
                .replace("{height}", "300")
                .replace("%{width}", "300")
                .replace("%{height}", "300")
        }
        return getDefaultProfileImage(userId, login)
    }

    fun getDefaultProfileImage(userId: String?, login: String? = null): String {
        val numericId = userId?.toLongOrNull()
            ?: login?.hashCode()?.toLong()?.let { abs(it) }
            ?: 1L
        val n = ((abs(numericId) % 4L) + 1L).coerceIn(1L, 4L)
        return "https://files.kick.com/images/profile_image/default$n.jpeg"
    }

    fun getDefaultBanner(channelIdOrUserId: String?, login: String? = null): String {
        val numericId = channelIdOrUserId?.toLongOrNull()
            ?: login?.hashCode()?.toLong()?.let { abs(it) }
            ?: 0L
        val n = ((abs(numericId) % 4L) + 1L).coerceIn(1L, 4L)
        return "https://files.kick.com/images/channel_banner/default$n.webp"
    }

    /**
     * Converts Kick's `"YYYY-MM-DD HH:mm:ss"` timestamps into ISO-8601 UTC (`"YYYY-MM-DDTHH:mm:ssZ"`)
     * so existing XtraPlus uptime / relative-time formatters work identically on both platforms.
     */
    fun normalizeTimestamp(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() && it != "null" } ?: return null
        if (trimmed.contains('T')) {
            return if (trimmed.endsWith("Z") || trimmed.contains('+') || trimmed.lastIndexOf('-') > 10) {
                trimmed
            } else {
                "${trimmed}Z"
            }
        }
        if (trimmed.length >= 19 && trimmed[10] == ' ') {
            return trimmed.substring(0, 10) + "T" + trimmed.substring(11, 19) + "Z"
        }
        return trimmed
    }

    /** Normalizes a Kick language label (e.g. "French", "English", "fr") into a 2-letter ISO code. */
    fun normalizeLanguageCode(raw: String?): String? {
        val v = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return when (v) {
            "french", "français", "francais", "fr" -> "fr"
            "english", "en" -> "en"
            "spanish", "español", "espanol", "es" -> "es"
            "german", "deutsch", "de" -> "de"
            "portuguese", "português", "portugues", "pt" -> "pt"
            "italian", "italiano", "it" -> "it"
            "russian", "русский", "ru" -> "ru"
            "turkish", "türkçe", "tr" -> "tr"
            "arabic", "ar" -> "ar"
            "polish", "polski", "pl" -> "pl"
            "japanese", "ja" -> "ja"
            "korean", "ko" -> "ko"
            "chinese", "zh" -> "zh"
            "dutch", "nl" -> "nl"
            "swedish", "sv" -> "sv"
            "romanian", "ro" -> "ro"
            "ukrainian", "uk" -> "uk"
            else -> v.substringBefore('-').substringBefore('_').takeIf { it.length in 2..3 }
        }
    }

    /** Converts a 2-letter ISO language code into Kick's display language name used by its browse API. */
    fun toKickLanguageQuery(code: String?): String? {
        val c = code?.trim()?.lowercase()?.substringBefore('-')?.substringBefore('_') ?: return null
        return when (c) {
            "fr" -> "French"
            "en" -> "English"
            "es" -> "Spanish"
            "de" -> "German"
            "pt" -> "Portuguese"
            "it" -> "Italian"
            "ru" -> "Russian"
            "tr" -> "Turkish"
            "ar" -> "Arabic"
            "pl" -> "Polish"
            "ja" -> "Japanese"
            "ko" -> "Korean"
            "zh" -> "Chinese"
            "nl" -> "Dutch"
            "sv" -> "Swedish"
            "ro" -> "Romanian"
            "uk" -> "Ukrainian"
            else -> null
        }
    }
}
