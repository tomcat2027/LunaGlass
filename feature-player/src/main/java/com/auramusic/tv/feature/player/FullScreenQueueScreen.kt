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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.auramusic.tv.core.audio.model.PlaybackState
import com.auramusic.tv.core.design.components.GlassStyle
import com.auramusic.tv.core.design.components.GlassSurface
import com.auramusic.tv.core.design.components.auraSpringFocus
import com.auramusic.tv.core.design.theme.AuraColors
import com.auramusic.tv.core.design.theme.AuraDimens
import com.auramusic.tv.core.design.theme.LocalAuraTypography
import kotlinx.coroutines.launch

/**
 * Full-screen queue view: Left 72% track list + Right 28% mini-player card.
 */
@Composable
fun FullScreenQueueScreen(
    playbackState: PlaybackState,
    accentColor: Color,
    onSkipTo: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onClear: () -> Unit,
    onSavePlaylist: () -> Unit,
    onClose: () -> Unit
) {
    val typography = LocalAuraTypography.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val initialFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { initialFocus.requestFocus() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AuraColors.DeepBackdrop.copy(alpha = 0.90f))
            .padding(horizontal = AuraDimens.SafeHorizontal, vertical = AuraDimens.SafeVertical)
    ) {
        Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            // Left 72% Queue List
            Column(modifier = Modifier.weight(0.72f).fillMaxHeight()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("播放队列（${playbackState.queue.size} 首）", style = typography.titleLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        QueueActionPill(
                            label = "定位当前",
                            glowColor = accentColor,
                            onClick = {
                                val idx = playbackState.currentIndex.coerceAtLeast(0)
                                scope.launch { listState.animateScrollToItem(idx) }
                            },
                            modifier = Modifier.focusRequester(initialFocus)
                        )
                        QueueActionPill("存为歌单", accentColor, onSavePlaylist)
                        QueueActionPill("清空队列", AuraColors.DangerAccent, onClear)
                        QueueActionPill("返回播放", accentColor, onClose)
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    itemsIndexed(playbackState.queue) { idx, track ->
                        val isCurrent = idx == playbackState.currentIndex
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .auraSpringFocus(accentColor, focusedScale = 1.02f, cornerRadius = 14.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (isCurrent) accentColor.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.05f))
                                                    .clickable { onSkipTo(idx) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(track.title, style = typography.listTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${track.artist} · ${track.album}", style = typography.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(track.codec, style = typography.microBadge)
                        }
                    }
                }
            }

            // Right 28% Mini-Player Card
            GlassSurface(
                style = GlassStyle.Drawer,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.weight(0.28f).fillMaxHeight()
            ) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(148.dp)
                            .clip(CircleShape)
                            .background(accentColor.copy(alpha = 0.35f)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (playbackState.currentTrack?.coverUri != null) {
                            AsyncImage(
                                model = playbackState.currentTrack?.coverUri,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Text("♪", style = typography.lyricFocus)
                        }
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = playbackState.currentTrack?.title ?: "等待起播",
                        style = typography.listTitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = playbackState.currentTrack?.artist.orEmpty(),
                        style = typography.subtitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = playbackState.currentTrack?.qualityBadge.orEmpty(),
                        style = typography.microBadge
                    )
                }
            }
        }
    }
}

@Composable
private fun QueueActionPill(
    label: String,
    glowColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val typography = LocalAuraTypography.current
    GlassSurface(
        style = GlassStyle.Pill,
        shape = RoundedCornerShape(999.dp),
        modifier = modifier
            .auraSpringFocus(glowColor, focusedScale = 1.06f, cornerRadius = 999.dp)
            .clickable(onClick = onClick)
    ) {
        Text(label, style = typography.microBadge, color = AuraColors.TextPrimary, modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp))
    }
}
