package com.auramusic.tv.feature.library

import android.view.KeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.auramusic.tv.core.design.components.GlassStyle
import com.auramusic.tv.core.design.components.GlassSurface
import com.auramusic.tv.core.design.components.auraSpringFocus
import com.auramusic.tv.core.design.theme.AuraColors
import com.auramusic.tv.core.design.theme.LocalAuraTypography
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Sidebar-free top floating optical glass capsule:
 * [Brand Emblem]   [ 曲库 | 最近播放 | 搜索 | (正在播放) | 设置 ]   [Clock]
 * - Main tabs switch immediately on D-pad focus (native Android TV ergonomics)
 * - Pressing DPAD_DOWN from any top item deterministically moves focus into the active page content
 */
@Composable
fun TopFloatingCapsule(
    visible: Boolean,
    selectedTab: TopNavTab,
    accentColor: Color,
    hasActivePlayback: Boolean,
    onSelectTab: (TopNavTab) -> Unit,
    onOpenNowPlaying: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    downFocusRequester: FocusRequester? = null
) {
    val typography = LocalAuraTypography.current
    val focusManager = LocalFocusManager.current
    var clockText by remember { mutableStateOf(formatNow()) }

    LaunchedEffect(Unit) {
        while (true) {
            clockText = formatNow()
            delay(15_000L)
        }
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(240)) + slideInVertically(tween(260)) { -it / 2 },
        exit = fadeOut(tween(220)) + slideOutVertically(tween(240)) { -it / 2 },
        modifier = modifier.fillMaxWidth()
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            // Left: Minimal Brand Emblem (non-focusable visual anchor)
            Row(
                modifier = Modifier.align(Alignment.CenterStart),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.10f))
                        .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = AuraColors.TextPrimary.copy(alpha = 0.90f),
                        modifier = Modifier.size(14.dp)
                    )
                }
                Text(
                    text = "露娜唱片",
                    style = typography.listTitle.copy(
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.4.sp
                    ),
                    color = AuraColors.TextPrimary.copy(alpha = 0.82f)
                )
            }

            // Center: Optical Floating Glass Pill Navigation
            GlassSurface(
                style = GlassStyle.Pill,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier
                    .align(Alignment.Center)
                    .onPreviewKeyEvent { keyEvent ->
                        if (keyEvent.type == KeyEventType.KeyDown &&
                            keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                        ) {
                            val movedByRequester = downFocusRequester?.let {
                                runCatching { it.requestFocus() }.isSuccess
                            } == true
                            if (!movedByRequester) {
                                focusManager.moveFocus(FocusDirection.Down)
                            }
                            true
                        } else {
                            false
                        }
                    }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TopNavTab.entries.forEach { tab ->
                        val selected = tab == selectedTab
                        val tabFocusRequester = if (selected) focusRequester else null
                        val tabBg by animateColorAsState(
                            targetValue = if (selected) Color.White.copy(alpha = 0.20f) else Color.Transparent,
                            animationSpec = tween(180),
                            label = "topTabBg"
                        )
                        val tabTextColor by animateColorAsState(
                            targetValue = if (selected) AuraColors.TextPrimary else AuraColors.TextSecondary,
                            animationSpec = tween(180),
                            label = "topTabText"
                        )
                        Box(
                            modifier = Modifier
                                .then(
                                    if (tabFocusRequester != null) {
                                        Modifier.focusRequester(tabFocusRequester)
                                    } else {
                                        Modifier
                                    }
                                )
                                .then(
                                    if (downFocusRequester != null) {
                                        Modifier.focusProperties { down = downFocusRequester }
                                    } else {
                                        Modifier
                                    }
                                )
                                .auraSpringFocus(
                                    glowColor = accentColor,
                                    focusedScale = 1.05f,
                                    cornerRadius = 999.dp,
                                    onFocused = { onSelectTab(tab) }
                                )
                                .clip(RoundedCornerShape(999.dp))
                                .background(tabBg)
                                .clickable {
                                    onSelectTab(tab)
                                    downFocusRequester?.let { runCatching { it.requestFocus() } }
                                }
                                .padding(horizontal = 18.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = tab.label,
                                style = typography.listTitle.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = tabTextColor
                            )
                        }

                        // Place "正在播放" directly after "搜索" (click-only so passing over it never hijacks navigation)
                        if (tab == TopNavTab.SEARCH && hasActivePlayback) {
                            Row(
                                modifier = Modifier
                                    .then(
                                        if (downFocusRequester != null) {
                                            Modifier.focusProperties { down = downFocusRequester }
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .auraSpringFocus(accentColor, focusedScale = 1.05f, cornerRadius = 999.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(accentColor.copy(alpha = 0.34f))
                                    .border(1.dp, accentColor.copy(alpha = 0.55f), RoundedCornerShape(999.dp))
                                    .clickable(onClick = onOpenNowPlaying)
                                    .padding(horizontal = 15.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.GraphicEq,
                                    contentDescription = null,
                                    tint = AuraColors.TextPrimary,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = "正在播放",
                                    style = typography.listTitle.copy(fontWeight = FontWeight.SemiBold),
                                    color = AuraColors.TextPrimary
                                )
                            }
                        }
                    }
                }
            }

            // Right: Minimal tabular-numeral clock
            Text(
                text = clockText,
                style = typography.microBadge.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = AuraColors.TextSecondary,
                modifier = Modifier.align(Alignment.CenterEnd)
            )
        }
    }
}

private fun formatNow(): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
