package com.github.andreyasadchy.xtra.platform

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Reactive global platform switcher state shared by Android TV Compose screens,
 * ViewModels, and Mobile fragments.
 *
 * When [kickEnabled] is false, [effectivePlatform] is strictly [PlatformFilter.TWITCH]
 * and zero Kick UI or network requests are ever triggered.
 */
object PlatformState {

    /** Official brand colors. */
    const val TWITCH_PURPLE: Int = 0xFF9147FF.toInt()
    const val KICK_GREEN: Int = 0xFF53FC18.toInt()

    private val _kickEnabled = MutableStateFlow(true)
    val kickEnabled: StateFlow<Boolean> = _kickEnabled.asStateFlow()

    private val _kickAutoGreenTheme = MutableStateFlow(true)
    val kickAutoGreenTheme: StateFlow<Boolean> = _kickAutoGreenTheme.asStateFlow()

    private val _activePlatform = MutableStateFlow(PlatformFilter.TWITCH)
    val activePlatform: StateFlow<PlatformFilter> = _activePlatform.asStateFlow()

    /** Compose snapshot states so TV Compose UI recomposes immediately without extra collectors. */
    var composePlatform by mutableStateOf(PlatformFilter.TWITCH)
        private set

    var composeKickEnabled by mutableStateOf(true)
        private set

    var composeKickAutoGreen by mutableStateOf(true)
        private set

    private var initialized = false

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        initialized = true
        reload(context)
    }

    @Synchronized
    fun reload(context: Context) {
        val prefs = context.applicationContext.prefs()
        val autoGreen = prefs.getBoolean(C.KICK_AUTO_GREEN_THEME, true)
        val saved = PlatformFilter.fromWire(prefs.getString(C.ACTIVE_PLATFORM, PlatformFilter.TWITCH.wire))
        val kickActive = saved != PlatformFilter.TWITCH

        _kickEnabled.value = kickActive
        _kickAutoGreenTheme.value = autoGreen
        _activePlatform.value = saved

        composeKickEnabled = kickActive
        composeKickAutoGreen = autoGreen
        composePlatform = saved
    }

    val current: PlatformFilter
        get() = _activePlatform.value

    val isKickUiVisible: Boolean
        get() = _activePlatform.value != PlatformFilter.TWITCH

    val shouldUseKickGreenTheme: Boolean
        get() = _kickAutoGreenTheme.value && _activePlatform.value == PlatformFilter.KICK

    /** True when cards should show explicit platform badges (in "All" mode). */
    val shouldShowPlatformBadges: Boolean
        get() = _activePlatform.value == PlatformFilter.ALL

    fun setPlatform(context: Context, filter: PlatformFilter) {
        val kickActive = filter != PlatformFilter.TWITCH
        context.applicationContext.prefs().edit {
            putString(C.ACTIVE_PLATFORM, filter.wire)
        }
        _kickEnabled.value = kickActive
        composeKickEnabled = kickActive
        if (_activePlatform.value == filter && composePlatform == filter) return
        _activePlatform.value = filter
        composePlatform = filter
    }

    fun cyclePlatform(context: Context): PlatformFilter {
        val next = _activePlatform.value.next()
        setPlatform(context, next)
        return next
    }

    fun setKickEnabled(context: Context, enabled: Boolean) {
        if (!enabled) {
            setPlatform(context, PlatformFilter.TWITCH)
        }
    }

    fun setKickAutoGreenTheme(context: Context, enabled: Boolean) {
        context.applicationContext.prefs().edit {
            putBoolean(C.KICK_AUTO_GREEN_THEME, enabled)
        }
        _kickAutoGreenTheme.value = enabled
        composeKickAutoGreen = enabled
    }

    /** Test-only helper to reset state cleanly in JVM unit tests. */
    internal fun resetForTest(
        kickEnabled: Boolean = true,
        activePlatform: PlatformFilter = PlatformFilter.TWITCH,
        autoGreen: Boolean = true,
    ) {
        val effective = if (kickEnabled) activePlatform else PlatformFilter.TWITCH
        _kickEnabled.value = kickEnabled
        _kickAutoGreenTheme.value = autoGreen
        _activePlatform.value = effective
        composeKickEnabled = kickEnabled
        composeKickAutoGreen = autoGreen
        composePlatform = effective
        initialized = false
    }
}
