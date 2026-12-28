package com.auramusic.tv.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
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
 * Unified right translucent obsidian glass drawer with contrast-safe left scrim and strict Focus Trap.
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
    val context = LocalContext.current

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
                // Recessed 3-Segment Header Tabs
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.05f))
                        .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    PlayerDrawerTab.entries.forEachIndexed { idx, tab ->
                        val selected = tab == activeTab
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .then(if (idx == 0) Modifier.focusRequester(initialFocus) else Modifier)
                                .auraSpringFocus(accentColor, focusedScale = 1.04f, cornerRadius = 10.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (selected) Color.White.copy(alpha = 0.18f) else Color.Transparent
                                )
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
                                color = AuraColors.HiResGold,
                                modifier = Modifier.padding(bottom = 8.dp)
                            )
                        }

                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(vertical = 2.dp, horizontal = 2.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            itemsIndexed(playbackState.queue) { index, track ->
                                val isCurrent = index == playbackState.currentIndex
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .auraSpringFocus(accentColor, focusedScale = 1.025f, cornerRadius = 13.dp)
                                        .clip(RoundedCornerShape(13.dp))
                                        .background(
                                            if (isCurrent) accentColor.copy(alpha = 0.22f)
                                            else Color.White.copy(alpha = 0.04f)
                                        )
                                        .border(
                                            width = 1.dp,
                                            color = if (isCurrent) accentColor.copy(alpha = 0.45f) else Color.Transparent,
                                            shape = RoundedCornerShape(13.dp)
                                        )
                                        .clickable { onSkipToIndex(index) }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    // Mini Album Cover Thumbnail
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(Color.White.copy(alpha = 0.09f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (track.coverUri != null) {
                                            val thumb = remember(track.coverUri) {
                                                ImageRequest.Builder(context)
                                                    .data(track.coverUri)
                                                    .size(120)
                                                    .build()
                                            }
                                            AsyncImage(
                                                model = thumb,
                                                contentDescription = track.album,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Rounded.MusicNote,
                                                contentDescription = null,
                                                tint = AuraColors.TextSecondary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                        if (isCurrent) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .background(Color.Black.copy(alpha = 0.48f)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.GraphicEq,
                                                    contentDescription = null,
                                                    tint = Color.White,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                    }

                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = track.title,
                                            style = typography.listTitle,
                                            color = if (isCurrent) Color.White else AuraColors.TextListTitle,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${track.artist} · ${track.codec}",
                                            style = typography.microBadge,
                                            color = if (isCurrent) AuraColors.TextPrimary.copy(alpha = 0.78f) else AuraColors.TextSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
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
                            text = "焦点移入即试听 · 按 OK 键锁定声学预设",
                            style = typography.microBadge,
                            color = AuraColors.TextSecondary,
                            modifier = Modifier.padding(bottom = 10.dp)
                        )
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(vertical = 2.dp, horizontal = 2.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            itemsIndexed(AcousticPreset.entries) { _, preset ->
                                val locked = settings.acousticPreset == preset
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .auraSpringFocus(
                                            glowColor = accentColor,
                                            focusedScale = 1.03f,
                                            cornerRadius = 14.dp,
                                            onFocused = { onPreviewPreset(preset) }
                                        )
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(if (locked) accentColor.copy(alpha = 0.26f) else Color.White.copy(alpha = 0.06f))
                                        .border(
                                            width = 1.dp,
                                            color = if (locked) accentColor.copy(alpha = 0.50f) else Color.White.copy(alpha = 0.06f),
                                            shape = RoundedCornerShape(14.dp)
                                        )
                                        .clickable { onLockPreset(preset) }
                                        .padding(horizontal = 14.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = preset.title,
                                            style = typography.listTitle,
                                            color = if (locked) Color.White else AuraColors.TextListTitle
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(text = preset.subtitle, style = typography.microBadge)
                                    }
                                    if (locked) {
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = "已启用",
                                            tint = Color.White,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    PlayerDrawerTab.QUICK_SETTINGS -> {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            contentPadding = PaddingValues(vertical = 2.dp, horizontal = 2.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            item {
                                QuickToggleRow(
                                    title = "睡眠定时",
                                    value = sleepMinutes?.let { "${it} 分钟" } ?: "关闭",
                                    isActive = sleepMinutes != null,
                                    accentColor = accentColor,
                                    onClick = onCycleSleep
                                )
                            }
                            item {
                                QuickToggleRow(
                                    title = "自动沉浸时长",
                                    value = "${settings.immersiveTimeoutSec} 秒",
                                    isActive = true,
                                    accentColor = accentColor,
                                    onClick = onCycleImmersive
                                )
                            }
                            item {
                                QuickToggleRow(
                                    title = "响度均衡 ReplayGain",
                                    value = settings.replayGainMode.label,
                                    isActive = settings.replayGainMode.name != "OFF",
                                    accentColor = accentColor,
                                    onClick = onCycleReplayGain
                                )
                            }
                            item {
                                QuickToggleRow(
                                    title = "音频律动光晕",
                                    value = if (settings.beatGlowEnabled) "开启" else "关闭",
                                    isActive = settings.beatGlowEnabled,
                                    accentColor = accentColor,
                                    onClick = onToggleBeatGlow
                                )
                            }
                            if (pairingUrl.isNotBlank()) {
                                item {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 6.dp)
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(Color.White.copy(alpha = 0.05f))
                                            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
                                            .padding(vertical = 12.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        QrCodeImage(content = pairingUrl, size = 116.dp)
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Text("微信 / 浏览器扫码遥控", style = typography.microBadge, color = AuraColors.TextSecondary)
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
            .background(glowColor.copy(alpha = 0.22f))
            .border(1.dp, glowColor.copy(alpha = 0.36f), RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text = label, style = typography.microBadge, color = AuraColors.TextPrimary)
    }
}

@Composable
private fun QuickToggleRow(
    title: String,
    value: String,
    isActive: Boolean,
    accentColor: Color,
    onClick: () -> Unit
) {
    val typography = LocalAuraTypography.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .auraSpringFocus(accentColor, focusedScale = 1.03f, cornerRadius = 13.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(13.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = title, style = typography.listTitle)
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(if (isActive) accentColor.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.08f))
                .padding(horizontal = 10.dp, vertical = 3.dp)
        ) {
            Text(
                text = value,
                style = typography.microBadge,
                color = if (isActive) Color.White else AuraColors.TextSecondary
            )
        }
    }
}
