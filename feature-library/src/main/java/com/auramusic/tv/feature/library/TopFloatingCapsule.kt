package com.auramusic.tv.feature.library

import android.view.KeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.unit.dp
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
 * Sidebar-free top floating glass capsule:
 * 曲库 | 搜索 | [正在播放] | 最近播放 | 设置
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
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TopNavTab.entries.forEach { tab ->
                        val selected = tab == selectedTab
                        val tabFocusRequester = if (selected) focusRequester else null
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
                                    focusedScale = 1.06f,
                                    cornerRadius = 999.dp,
                                    onFocused = { onSelectTab(tab) }
                                )
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (selected) Color.White.copy(alpha = 0.22f) else Color.Transparent)
                                .clickable {
                                    onSelectTab(tab)
                                    downFocusRequester?.let { runCatching { it.requestFocus() } }
                                }
                                .padding(horizontal = 18.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = tab.label,
                                style = typography.listTitle,
                                color = if (selected) AuraColors.TextPrimary else AuraColors.TextSecondary
                            )
                        }

                        // Place "正在播放" directly after "搜索" (click-only so passing over it never hijacks navigation)
                        if (tab == TopNavTab.SEARCH && hasActivePlayback) {
                            Box(
                                modifier = Modifier
                                    .then(
                                        if (downFocusRequester != null) {
                                            Modifier.focusProperties { down = downFocusRequester }
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .auraSpringFocus(accentColor, focusedScale = 1.06f, cornerRadius = 999.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(accentColor.copy(alpha = 0.35f))
                                    .clickable(onClick = onOpenNowPlaying)
                                    .padding(horizontal = 16.dp, vertical = 7.dp)
                            ) {
                                Text("正在播放", style = typography.listTitle, color = AuraColors.TextPrimary)
                            }
                        }
                    }
                }
            }

            // Minimal top-right clock
            Text(
                text = clockText,
                style = typography.microBadge,
                modifier = Modifier.align(Alignment.CenterEnd)
            )
        }
    }
}

private fun formatNow(): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
