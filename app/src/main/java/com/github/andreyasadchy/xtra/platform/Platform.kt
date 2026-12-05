package com.github.andreyasadchy.xtra.platform

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Streaming platform backing an entity (stream, game, video, clip, channel, follow, playback).
 * Defaults to [TWITCH] everywhere so existing Twitch behavior and storage remain 100% compatible.
 */
@Parcelize
enum class Platform(val wire: String) : Parcelable {
    TWITCH("twitch"),
    KICK("kick");

    companion object {
        fun fromWire(value: String?): Platform = when (value?.trim()?.lowercase()) {
            "kick" -> KICK
            else -> TWITCH
        }

        /**
         * Namespaces per-channel local keys (favorites, blacklist, recent channels, multistream)
         * while keeping Twitch keys completely unchanged for backward compatibility with existing
         * installs and backups.
         */
        fun scopedKey(platform: Platform, key: String): String {
            val normalized = key.trim().lowercase()
            return if (platform == KICK) "kick:$normalized" else normalized
        }

        fun parseScopedKey(raw: String): Pair<Platform, String> {
            val trimmed = raw.trim()
            return if (trimmed.startsWith("kick:", ignoreCase = true)) {
                KICK to trimmed.substring(5).lowercase()
            } else {
                TWITCH to trimmed.lowercase()
            }
        }
    }
}

/**
 * Active browsing filter selected by the user in the TV/Mobile switcher.
 */
enum class PlatformFilter(val wire: String) {
    TWITCH("twitch"),
    KICK("kick"),
    ALL("all");

    val includesTwitch: Boolean
        get() = this == TWITCH || this == ALL

    val includesKick: Boolean
        get() = this == KICK || this == ALL

    fun includes(platform: Platform): Boolean = when (platform) {
        Platform.TWITCH -> includesTwitch
        Platform.KICK -> includesKick
    }

    fun next(): PlatformFilter = when (this) {
        TWITCH -> KICK
        KICK -> ALL
        ALL -> TWITCH
    }

    companion object {
        fun fromWire(value: String?): PlatformFilter = when (value?.trim()?.lowercase()) {
            "kick" -> KICK
            "all" -> ALL
            else -> TWITCH
        }
    }
}
