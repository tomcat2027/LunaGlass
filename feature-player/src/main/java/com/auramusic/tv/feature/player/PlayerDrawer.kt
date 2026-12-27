package com.auramusic.tv.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.auramusic.tv.core.audio.model.AcousticPreset
import com.auramusic.tv.core.audio.model.PlaybackState
import com.auramusic.tv.core.data.prefs.UserSettings
import com.auramusic.tv.core.design.components.GlassStyle
import com.auramusic.tv.core.design.components.GlassSurface
import com.auramusic.tv.core.design.components.QrCodeImage
import com.auramusic.tv.core.design.components.auraSpringFocus
import com.auramusic.tv.core.design.theme.AuraColors
import com.auramusic.tv.core.design.theme.AuraDimens
import com.auramusic.tv.core.design.theme.LocalAuraTypography

/**
 * Unified right translucent glass drawer with 25% left scrim and strict Focus Trap.
 * Tabs: 播放队列 | 音效 | 快捷设置
 */
@Composable
fun PlayerDrawer(
    activeTab: PlayerDrawerTab,
    playbackState: PlaybackState,
    settings: UserSettings,
    sleepMinutes: Int?,
    pairingUrl: String,
    queueActionMessage: String?,
    accentColor: Color,
    onSelectTab: (PlayerDrawerTab) -> Unit,
    onSkipToIndex: (Int) -> Unit,
    onSaveQueueAsPlaylist: () -> Unit,
    onClearQueue: () -> Unit,
    onPreviewPreset: (AcousticPreset) -> Unit,
    onLockPreset: (AcousticPreset) -> Unit,
    onCycleSleep: () -> Unit,
    onCycleImmersive: () -> Unit,
    onToggleBeatGlow: () -> Unit,
    onCycleReplayGain: () -> Unit = {}
) {
    val typography = LocalAuraTypography.current
    val initialFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { initialFocus.requestFocus() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AuraColors.DrawerLeftScrim)
            .padding(horizontal = AuraDimens.SafeHorizontal, vertical = AuraDimens.SafeVertical)
    ) {
        GlassSurface(
            style = GlassStyle.Drawer,
            shape = RoundedCornerShape(AuraDimens.DrawerCornerRadius),
            modifier = Modifier
                .width(AuraDimens.DrawerWidth)
                .fillMaxHeight()
                .align(Alignment.CenterEnd)
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(18.dp)) {
                // 3-Segment Header Tabs
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PlayerDrawerTab.entries.forEachIndexed { idx, tab ->
                        val selected = tab == activeTab
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .then(if (idx == 0) Modifier.focusRequester(initialFocus) else Modifier)
                                .auraSpringFocus(accentColor, focusedScale = 1.05f, cornerRadius = 12.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (selected) Color.White.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.06f))
                                .clickable { onSelectTab(tab) }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = tab.label,
                                style = typography.microBadge,
                                color = if (selected) AuraColors.TextPrimary else AuraColors.TextSecondary
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                when (activeTab) {
                    PlayerDrawerTab.QUEUE -> {
                        if (!queueActionMessage.isNullOrBlank()) {
                            Text(
                                text = queueActionMessage,
                                style = typography.microBadge,
                                color = AuraColors.TextPrimary,
                                modifier = Modifier.padding(bottom = 8.dp)
                            )
                        }

                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            itemsIndexed(playbackState.queue) { index, track ->
                                val isCurrent = index == playbackState.currentIndex
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .auraSpringFocus(accentColor, focusedScale = 1.03f, cornerRadius = 12.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (isCurrent) Color.White.copy(alpha = 0.16f) else Color.Transparent)
                                        .clickable { onSkipToIndex(index) }
                                        .padding(horizontal = 12.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        text = if (isCurrent) "▶ ${track.title}" else track.title,
                                        style = typography.listTitle,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${track.artist} · ${track.codec}",
                                        style = typography.microBadge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        if (playbackState.queue.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                DrawerFooterButton(
                                    label = "存为歌单",
                                    glowColor = accentColor,
                                    modifier = Modifier.weight(1f),
                                    onClick = onSaveQueueAsPlaylist
                                )
                                DrawerFooterButton(
                                    label = "清空队列",
                                    glowColor = AuraColors.DangerAccent,
                                    modifier = Modifier.weight(1f),
                                    onClick = onClearQueue
                                )
                            }
                        }
                    }

                    PlayerDrawerTab.ACOUSTIC -> {
                        Text(
                            text = "焦点移入即试听，按 OK 锁定",
                            style = typography.microBadge,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            itemsIndexed(AcousticPreset.entries) { _, preset ->
                                val locked = settings.acousticPreset == preset
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .auraSpringFocus(
                                            glowColor = accentColor,
                                            focusedScale = 1.04f,
                                            cornerRadius = 14.dp,
                                            onFocused = { onPreviewPreset(preset) }
                                        )
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(if (locked) accentColor.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.06f))
                                        .clickable { onLockPreset(preset) }
                                        .padding(12.dp)
                                ) {
                                    Text(
                                        text = if (locked) "${preset.title} · 已启用" else preset.title,
                                        style = typography.listTitle
                                    )
                                    Text(text = preset.subtitle, style = typography.microBadge)
                                }
                            }
                        }
                    }

                    PlayerDrawerTab.QUICK_SETTINGS -> {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            item {
                                QuickToggleRow(
                                    title = "睡眠定时",
                                    value = sleepMinutes?.let { "${it} 分钟" } ?: "关闭",
                                    accentColor = accentColor,
                                    onClick = onCycleSleep
                                )
                            }
                            item {
                                QuickToggleRow(
                                    title = "自动沉浸时长",
                                    value = "${settings.immersiveTimeoutSec} 秒",
                                    accentColor = accentColor,
                                    onClick = onCycleImmersive
                                )
                            }
                            item {
                                QuickToggleRow(
                                    title = "响度均衡 ReplayGain",
                                    value = settings.replayGainMode.label,
                                    accentColor = accentColor,
                                    onClick = onCycleReplayGain
                                )
                            }
                            item {
                                QuickToggleRow(
                                    title = "音频律动光晕",
                                    value = if (settings.beatGlowEnabled) "开启" else "关闭",
                                    accentColor = accentColor,
                                    onClick = onToggleBeatGlow
                                )
                            }
                            if (pairingUrl.isNotBlank()) {
                                item {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        QrCodeImage(content = pairingUrl, size = 128.dp)
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text("微信 / 浏览器扫码遥控", style = typography.microBadge)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerFooterButton(
    label: String,
    glowColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val typography = LocalAuraTypography.current
    Box(
        modifier = modifier
            .auraSpringFocus(glowColor, focusedScale = 1.04f, cornerRadius = 12.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(glowColor.copy(alpha = 0.24f))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text = label, style = typography.microBadge, color = AuraColors.TextPrimary)
    }
}

@Composable
private fun QuickToggleRow(
    title: String,
    value: String,
    accentColor: Color,
    onClick: () -> Unit
) {
    val typography = LocalAuraTypography.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .auraSpringFocus(accentColor, focusedScale = 1.03f, cornerRadius = 12.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.07f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = title, style = typography.listTitle)
        Text(text = value, style = typography.microBadge, color = AuraColors.TextPrimary)
    }
}
