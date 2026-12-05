package com.github.andreyasadchy.xtra.ui.tv

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.ui.Game
import com.github.andreyasadchy.xtra.platform.Platform
import com.github.andreyasadchy.xtra.platform.PlatformFilter
import com.github.andreyasadchy.xtra.platform.PlatformState

/**
 * Reusable Android TV Compose components for the Twitch / Kick / All switcher
 * and official platform logo badges on stream & category cards.
 */

@Composable
fun PlatformLogoBadge(
    platform: Platform,
    modifier: Modifier = Modifier,
    small: Boolean = false,
) {
    val iconRes = if (platform == Platform.KICK) R.drawable.ic_platform_kick else R.drawable.ic_platform_twitch
    val borderColor = if (platform == Platform.KICK) Color(0x6653FC18) else Color(0x669147FF)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xCC0E0E12))
            .border(1.dp, borderColor, RoundedCornerShape(6.dp))
            .padding(horizontal = if (small) 5.dp else 6.dp, vertical = if (small) 3.dp else 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = platform.wire,
            tint = Color.Unspecified,
            modifier = Modifier.size(if (small) 12.dp else 14.dp),
        )
    }
}

@Composable
fun CategoryPlatformBadges(
    game: Game,
    modifier: Modifier = Modifier,
) {
    val hasBoth = game.isDualPlatform
    val borderColor = when {
        hasBoth -> Color(0x44FFFFFF)
        game.hasKick -> Color(0x6653FC18)
        else -> Color(0x669147FF)
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xCC0E0E12))
            .border(1.dp, borderColor, RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (game.hasTwitch) {
            Icon(
                painter = painterResource(R.drawable.ic_platform_twitch),
                contentDescription = "Twitch",
                tint = Color.Unspecified,
                modifier = Modifier.size(13.dp),
            )
        }
        if (game.hasKick) {
            Icon(
                painter = painterResource(R.drawable.ic_platform_kick),
                contentDescription = "Kick",
                tint = Color.Unspecified,
                modifier = Modifier.size(12.dp),
            )
        }
    }
}

/**
 * Quick platform switcher pill placed next to the Refresh button on the TV Home top bar.
 * Pressing OK cycles smoothly between Twitch -> Kick -> All.
 */
@Composable
fun TvPlatformQuickPill(
    modifier: Modifier = Modifier,
    onCycle: () -> Unit,
) {
    val active = PlatformState.composePlatform
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()

    val iconRes = when (active) {
        PlatformFilter.TWITCH -> R.drawable.ic_platform_twitch
        PlatformFilter.KICK -> R.drawable.ic_platform_kick
        PlatformFilter.ALL -> R.drawable.ic_platform_all
    }
    val label = when (active) {
        PlatformFilter.TWITCH -> stringResource(R.string.platform_twitch)
        PlatformFilter.KICK -> stringResource(R.string.platform_kick)
        PlatformFilter.ALL -> stringResource(R.string.platform_all)
    }
    val accentColor by animateColorAsState(
        targetValue = when (active) {
            PlatformFilter.TWITCH -> Color(0xFF9147FF)
            PlatformFilter.KICK -> Color(0xFF53FC18)
            PlatformFilter.ALL -> Color.White
        },
        animationSpec = tween(220),
        label = "platformPillAccent",
    )
    val bgColor = if (focused) TvColors.focused else Color(0xCC181720)
    val contentColor = if (focused) Color(0xFF111014) else Color.White

    Row(
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(bgColor)
            .border(
                width = if (focused) 0.dp else 1.dp,
                color = if (focused) Color.Transparent else accentColor.copy(alpha = 0.45f),
                shape = RoundedCornerShape(999.dp),
            )
            .clickable(interactionSource = interaction, indication = null, onClick = onCycle)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = Color.Unspecified,
            modifier = Modifier.size(if (active == PlatformFilter.ALL) 20.dp else 15.dp),
        )
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            maxLines = 1,
        )
    }
}

/**
 * 3-way platform selector embedded inside the TV Side Menu (Open state = 3 pills with official logos,
 * Compact Rail = single active logo icon that cycles on OK).
 */
@Composable
fun TvSideMenuPlatformSwitcher(
    collapsed: Boolean,
    openProgress: Float,
    focusRequester: FocusRequester,
    onFocused: (Boolean) -> Unit,
    onSelect: (PlatformFilter) -> Unit,
    onCycle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val active = PlatformState.composePlatform
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()

    val modes = remember {
        listOf(
            Triple(PlatformFilter.TWITCH, R.drawable.ic_platform_twitch, R.string.platform_twitch),
            Triple(PlatformFilter.KICK, R.drawable.ic_platform_kick, R.string.platform_kick),
            Triple(PlatformFilter.ALL, R.drawable.ic_platform_all, R.string.platform_all),
        )
    }

    val containerBg = if (focused && !collapsed) Color(0x33FFFFFF) else Color(0x18FFFFFF)
    val containerBorder = if (focused) TvColors.focused else Color(0x26FFFFFF)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(containerBg)
            .border(if (focused) 1.5.dp else 1.dp, containerBorder, RoundedCornerShape(10.dp))
            .focusRequester(focusRequester)
            .onFocusChanged { onFocused(it.isFocused) }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionLeft -> {
                        val prev = when (active) {
                            PlatformFilter.TWITCH -> PlatformFilter.ALL
                            PlatformFilter.KICK -> PlatformFilter.TWITCH
                            PlatformFilter.ALL -> PlatformFilter.KICK
                        }
                        onSelect(prev)
                        true
                    }
                    Key.DirectionRight -> {
                        if (active != PlatformFilter.ALL) {
                            val next = if (active == PlatformFilter.TWITCH) PlatformFilter.KICK else PlatformFilter.ALL
                            onSelect(next)
                            true
                        } else {
                            // Let Right at rightmost segment exit the side menu to content cleanly
                            false
                        }
                    }
                    else -> false
                }
            }
            .clickable(interactionSource = interaction, indication = null, onClick = onCycle)
            .focusable(interactionSource = interaction)
            .padding(3.dp),
        contentAlignment = if (collapsed) Alignment.CenterStart else Alignment.Center,
    ) {
        if (collapsed || openProgress < 0.35f) {
            val iconRes = when (active) {
                PlatformFilter.TWITCH -> R.drawable.ic_platform_twitch
                PlatformFilter.KICK -> R.drawable.ic_platform_kick
                PlatformFilter.ALL -> R.drawable.ic_platform_all
            }
            Box(
                modifier = Modifier.width(34.dp).height(34.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = active.wire,
                    tint = Color.Unspecified,
                    modifier = Modifier.size(if (active == PlatformFilter.ALL) 20.dp else 17.dp),
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                modes.forEach { (filter, iconRes, labelRes) ->
                    val selected = active == filter
                    val pillBg by animateColorAsState(
                        targetValue = when {
                            selected && filter == PlatformFilter.TWITCH -> Color(0x559147FF)
                            selected && filter == PlatformFilter.KICK -> Color(0x4453FC18)
                            selected -> Color(0x3DFFFFFF)
                            else -> Color.Transparent
                        },
                        animationSpec = tween(200),
                        label = "sideSegBg",
                    )
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .height(32.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(pillBg)
                            .padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painter = painterResource(iconRes),
                            contentDescription = null,
                            tint = Color.Unspecified,
                            modifier = Modifier.size(if (filter == PlatformFilter.ALL) 17.dp else 13.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = stringResource(labelRes),
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) Color.White else Color(0xB3FFFFFF),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
