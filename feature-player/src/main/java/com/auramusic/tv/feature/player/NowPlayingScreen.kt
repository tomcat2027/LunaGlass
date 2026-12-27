package com.auramusic.tv.feature.player

import android.view.KeyEvent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import kotlin.math.sin
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.derivedStateOf
import com.auramusic.tv.core.design.components.AmbientPalette
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.media3.common.util.UnstableApi
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil3.BitmapImage
import coil3.compose.AsyncImage
import com.auramusic.tv.core.audio.model.RepeatMode
import com.auramusic.tv.core.design.components.AmbientBackground
import com.auramusic.tv.core.design.components.GlassStyle
import com.auramusic.tv.core.design.components.GlassSurface
import com.auramusic.tv.core.design.components.auraSpringFocus
import com.auramusic.tv.core.design.components.extractAmbientPalette
import com.auramusic.tv.core.design.theme.AuraColors
import com.auramusic.tv.core.design.theme.AuraDimens
import com.auramusic.tv.core.design.theme.LocalAuraTypography
import com.auramusic.tv.core.design.theme.LocalPerformanceMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

@OptIn(ExperimentalFoundationApi::class)
@UnstableApi
@Composable
fun NowPlayingScreen(
    onBackToLibrary: () -> Unit,
    viewModel: PlayerViewModel = hiltViewModel()
) {
    val live = viewModel.playbackState.collectAsState()
    // Read the fast-changing position only in the draw phase and key handlers.
    val state by remember(live) { derivedStateOf { live.value.copy(positionMs = 0L) } }
    val lyrics by viewModel.lyrics.collectAsState()
    val activeLyricIndex by viewModel.activeLyricIndex.collectAsState()
    val palette by viewModel.ambientPalette.collectAsState()
    val isImmersive by viewModel.isImmersive.collectAsState()
    val isDrawerOpen by viewModel.isDrawerOpen.collectAsState()
    val drawerTab by viewModel.drawerTab.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val pairingUrl by viewModel.pairingUrl.collectAsState()
    val sleepMinutes by viewModel.sleepTimerMinutes.collectAsState()
    val queueActionMessage by viewModel.queueActionMessage.collectAsState()

    val typography = LocalAuraTypography.current
    val performanceMode = LocalPerformanceMode.current
    val playPauseFocus = remember { FocusRequester() }
    val paletteScope = rememberCoroutineScope()
    var seekOverlayText by remember { mutableStateOf<String?>(null) }

    // Always enter the player in the interactive state (controls + focus visible)
    LaunchedEffect(Unit) { viewModel.onUserInteraction() }

    // Persist exact playback position whenever leaving NowPlayingScreen
    DisposableEffect(Unit) {
        onDispose { viewModel.persistCurrentPosition() }
    }

    BackHandler {
        if (isDrawerOpen) {
            viewModel.closeDrawer()
        } else {
            viewModel.persistCurrentPosition()
            onBackToLibrary()
        }
    }

    LaunchedEffect(seekOverlayText) {
        if (seekOverlayText != null) {
            delay(1500L)
            seekOverlayText = null
        }
    }

    LaunchedEffect(isImmersive, isDrawerOpen) {
        if (!isImmersive && !isDrawerOpen) {
            runCatching { playPauseFocus.requestFocus() }
        }
    }

    val coverScale by animateFloatAsState(
        targetValue = if (isImmersive) 1.06f else 1.0f,
        animationSpec = tween(durationMillis = 600, easing = FastOutSlowInEasing),
        label = "immersiveCoverScale"
    )
    val coverOffsetY by animateDpAsState(
        targetValue = if (isImmersive) 10.dp else 0.dp,
        animationSpec = tween(durationMillis = 600, easing = FastOutSlowInEasing),
        label = "immersiveCoverOffsetY"
    )

    // Read phase inside graphicsLayer so the drift never recomposes the player.
    val drift = if (isImmersive) {
        val phase = remember { Animatable(0f) }
        LaunchedEffect(phase) {
            while (true) {
                phase.animateTo(1f, tween(60_000, easing = LinearEasing))
                phase.snapTo(0f)
            }
        }
        Modifier.graphicsLayer {
            val angle = phase.value * (2 * Math.PI)
            translationX = 6.dp.toPx() * sin(angle).toFloat()
            translationY = 6.dp.toPx() * sin(2 * angle).toFloat()
        }
    } else Modifier

    val glowEnabled = settings.beatGlowEnabled && !performanceMode
    AmbientBackground(palette = palette) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onPreviewKeyEvent { keyEvent ->
                    if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val nativeCode = keyEvent.nativeKeyEvent.keyCode

                    if (nativeCode == KeyEvent.KEYCODE_BACK) {
                        if (isDrawerOpen) {
                            viewModel.closeDrawer()
                        } else {
                            viewModel.persistCurrentPosition()
                            onBackToLibrary()
                        }
                        return@onPreviewKeyEvent true
                    }

                    if (nativeCode == KeyEvent.KEYCODE_MENU) {
                        if (isDrawerOpen) viewModel.closeDrawer() else viewModel.openDrawer()
                        return@onPreviewKeyEvent true
                    }

                    if (isImmersive) {
                        viewModel.onUserInteraction()
                        if (nativeCode == KeyEvent.KEYCODE_DPAD_CENTER || nativeCode == KeyEvent.KEYCODE_ENTER) {
                            viewModel.playbackEngine.togglePlayPause()
                        } else if (nativeCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                            if (keyEvent.nativeKeyEvent.repeatCount > 0) {
                                viewModel.playbackEngine.seekBy(10_000L)
                                seekOverlayText = formatTime(viewModel.playbackState.value.positionMs)
                            } else {
                                viewModel.playbackEngine.next()
                            }
                        } else if (nativeCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                            if (keyEvent.nativeKeyEvent.repeatCount > 0) {
                                viewModel.playbackEngine.seekBy(-10_000L)
                                seekOverlayText = formatTime(viewModel.playbackState.value.positionMs)
                            } else {
                                viewModel.playbackEngine.previous()
                            }
                        }
                        return@onPreviewKeyEvent true
                    }

                    viewModel.onUserInteraction()
                    false
                }
        ) {
            // Main Stage (locked from focus when drawer is open -> strict Focus Trap)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(drift)
                    .focusProperties { canFocus = !isDrawerOpen }
                    .padding(horizontal = AuraDimens.SafeHorizontal, vertical = AuraDimens.SafeVertical)
            ) {
                // Split Stage: Left 42% Visual Vinyl + Right 54% Fading-Edge Lyrics
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = if (isImmersive) 0.dp else 68.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(0.42f)
                            .graphicsLayer {
                                translationY = coverOffsetY.toPx()
                                scaleX = coverScale
                                scaleY = coverScale
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(
                            modifier = Modifier.size(AuraDimens.PlayerRingDiameter + 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            BeatGlow(viewModel, palette, glowEnabled, state.isPlaying)

                            Canvas(modifier = Modifier.size(AuraDimens.PlayerRingDiameter)) {
                                val strokePx = AuraDimens.PlayerRingStroke.toPx()
                                drawCircle(
                                    color = Color.White.copy(alpha = 0.14f),
                                    style = Stroke(width = strokePx)
                                )
                                drawArc(
                                    color = Color.White.copy(alpha = 0.90f),
                                    startAngle = -90f,
                                    sweepAngle = live.value.progress * 360f,
                                    useCenter = false,
                                    style = Stroke(width = strokePx, cap = StrokeCap.Round)
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .size(AuraDimens.PlayerCoverDiameter)
                                    .clip(CircleShape)
                                    .background(palette.primary.copy(alpha = 0.65f)),
                                contentAlignment = Alignment.Center
                            ) {
                                if (state.currentTrack?.coverUri != null) {
                                    AsyncImage(
                                        model = state.currentTrack?.coverUri,
                                        contentDescription = state.currentTrack?.album,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                        onSuccess = { success ->
                                            val bitmap = (success.result.image as? BitmapImage)?.bitmap
                                            if (bitmap != null && !bitmap.isRecycled) {
                                                paletteScope.launch {
                                                    viewModel.updatePalette(extractAmbientPalette(bitmap))
                                                }
                                            }
                                        }
                                    )
                                } else {
                                    Text(
                                        text = state.currentTrack?.album?.take(1)?.uppercase() ?: "♪",
                                        style = typography.lyricFocus,
                                        color = AuraColors.TextPrimary.copy(alpha = 0.8f)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        Text(
                            text = state.currentTrack?.title ?: "未选择曲目",
                            style = typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth(0.9f)
                                .basicMarquee()
                        )

                        Spacer(modifier = Modifier.height(4.dp))

                        Text(
                            text = state.currentTrack?.artist ?: "露娜唱片",
                            style = typography.subtitle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        GlassSurface(
                            style = GlassStyle.Pill,
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.padding(horizontal = 4.dp)
                        ) {
                            Text(
                                text = seekOverlayText ?: (state.currentTrack?.qualityBadge ?: "FLAC · 24bit/96kHz"),
                                style = typography.microBadge,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(24.dp))

                    // Right 54% Synced Lyrics Area with 48dp Fading Edge
                    Box(
                        modifier = Modifier
                            .weight(0.54f)
                            .fillMaxHeight(0.82f)
                            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                            .drawWithContent {
                                drawContent()
                                val fadePx = 48.dp.toPx()
                                val ratio = (fadePx / size.height).coerceIn(0.05f, 0.25f)
                                drawRect(
                                    brush = Brush.verticalGradient(
                                        0f to Color.Transparent,
                                        ratio to Color.Black,
                                        (1f - ratio) to Color.Black,
                                        1f to Color.Transparent
                                    ),
                                    blendMode = BlendMode.DstIn
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (lyrics.isEmpty()) {
                            Text(
                                text = "纯音乐 · 静享黑胶氛围",
                                style = typography.lyricNear,
                                textAlign = TextAlign.Center
                            )
                        } else {
                            val listState = rememberLazyListState()
                            LaunchedEffect(activeLyricIndex) {
                                if (activeLyricIndex >= 0) {
                                    listState.animateScrollToItem(
                                        index = (activeLyricIndex - 2).coerceAtLeast(0)
                                    )
                                }
                            }
                            LazyColumn(
                                state = listState,
                                verticalArrangement = Arrangement.spacedBy(18.dp),
                                modifier = Modifier.fillMaxSize().padding(vertical = 48.dp)
                            ) {
                                itemsIndexed(lyrics) { idx, line ->
                                    val distance = abs(idx - activeLyricIndex)
                                    val style = when (distance) {
                                        0 -> typography.lyricFocus
                                        1 -> typography.lyricNear
                                        else -> typography.lyricFar
                                    }
                                    Column {
                                        Text(text = line.text, style = style)
                                        if (!line.secondaryText.isNullOrBlank()) {
                                            Text(
                                                text = line.secondaryText.orEmpty(),
                                                style = typography.subtitle.copy(
                                                    color = style.color.copy(alpha = style.color.alpha * 0.78f)
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Single clean bottom control focus line (7 buttons: Shuffle | Repeat | Prev | Play/Pause | Next | Fav | Queue/Menu)
                AnimatedVisibility(
                    visible = !isImmersive && !isDrawerOpen,
                    enter = fadeIn(tween(220)),
                    exit = fadeOut(tween(350)),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 4.dp)
                ) {
                    GlassSurface(
                        style = GlassStyle.Pill,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.height(AuraDimens.ControlPillHeight)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxHeight()
                                .padding(horizontal = 18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            ControlPillButton(
                                icon = Icons.Rounded.Shuffle,
                                label = if (state.shuffleEnabled) "随机播放：开" else "随机播放：关",
                                glowColor = palette.accent,
                                isHighlighted = state.shuffleEnabled,
                                onClick = { viewModel.playbackEngine.toggleShuffle() }
                            )
                            ControlPillButton(
                                icon = if (state.repeatMode == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                                label = "循环模式",
                                glowColor = palette.accent,
                                isHighlighted = state.repeatMode != RepeatMode.OFF,
                                onClick = { viewModel.playbackEngine.cycleRepeatMode() }
                            )
                            ControlPillButton(
                                icon = Icons.Rounded.SkipPrevious,
                                label = "上一曲",
                                glowColor = palette.accent,
                                onClick = { viewModel.playbackEngine.previous() }
                            )
                            ControlPillButton(
                                icon = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                label = if (state.isPlaying) "暂停" else "播放",
                                size = 44.dp,
                                glowColor = palette.accent,
                                modifier = Modifier.focusRequester(playPauseFocus),
                                onClick = { viewModel.playbackEngine.togglePlayPause() }
                            )
                            ControlPillButton(
                                icon = Icons.Rounded.SkipNext,
                                label = "下一曲",
                                glowColor = palette.accent,
                                onClick = { viewModel.playbackEngine.next() }
                            )
                            ControlPillButton(
                                icon = if (state.currentTrack?.isFavorite == true) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                label = "收藏",
                                glowColor = palette.accent,
                                isHighlighted = state.currentTrack?.isFavorite == true,
                                onClick = { viewModel.toggleFavoriteCurrent() }
                            )
                            ControlPillButton(
                                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                                label = "队列与菜单",
                                glowColor = palette.accent,
                                onClick = { viewModel.openDrawer(PlayerDrawerTab.QUEUE) }
                            )
                        }
                    }
                }
            }

            // Unified Right Translucent Glass Drawer (Focus Trap)
            AnimatedVisibility(
                visible = isDrawerOpen,
                enter = fadeIn(tween(220)),
                exit = fadeOut(tween(180))
            ) {
                PlayerDrawer(
                    activeTab = drawerTab,
                    playbackState = state,
                    settings = settings,
                    sleepMinutes = sleepMinutes,
                    pairingUrl = pairingUrl,
                    queueActionMessage = queueActionMessage,
                    accentColor = palette.accent,
                    onSelectTab = viewModel::selectDrawerTab,
                    onSkipToIndex = { viewModel.playbackEngine.skipToQueueIndex(it) },
                    onSaveQueueAsPlaylist = viewModel::saveCurrentQueueAsPlaylist,
                    onClearQueue = { viewModel.playbackEngine.clearQueue() },
                    onPreviewPreset = viewModel::previewAcousticPreset,
                    onLockPreset = viewModel::lockAcousticPreset,
                    onCycleSleep = viewModel::cycleSleepTimer,
                    onCycleImmersive = viewModel::cycleImmersiveTimeout,
                    onCycleReplayGain = viewModel::cycleReplayGain,
                    onToggleBeatGlow = viewModel::toggleBeatGlow
                )
            }
        }
    }
}

@Composable
private fun ControlPillButton(
    icon: ImageVector,
    label: String,
    glowColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    isHighlighted: Boolean = false
) {
    val bgColor = when {
        size >= 44.dp -> Color.White.copy(alpha = 0.22f)
        isHighlighted -> glowColor.copy(alpha = 0.42f)
        else -> Color.White.copy(alpha = 0.08f)
    }
    Box(
        modifier = modifier
            .size(size)
            .auraSpringFocus(glowColor = glowColor, focusedScale = 1.12f, cornerRadius = 999.dp, shape = CircleShape)
            .clip(CircleShape)
            .background(bgColor)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = AuraColors.TextPrimary,
            modifier = Modifier.size(if (size >= 44.dp) 24.dp else 19.dp)
        )
    }
}

private fun formatTime(ms: Long): String {
    val sec = (ms / 1000L).coerceAtLeast(0L)
    return "%d:%02d".format(sec / 60, sec % 60)
}

@UnstableApi
@Composable
private fun BeatGlow(viewModel: PlayerViewModel, palette: AmbientPalette, glowEnabled: Boolean, playing: Boolean) {
    val beatEnergy = if (glowEnabled && playing) viewModel.beatEnergy.collectAsState().value else 0f
    val targetGlowScale = if (glowEnabled && playing) 1.00f + (beatEnergy * 0.12f) else 1.00f
    val targetGlowAlpha = if (glowEnabled && playing) 0.25f + (beatEnergy * 0.30f) else 0.18f
    val glowScale by animateFloatAsState(
        targetValue = targetGlowScale,
        animationSpec = tween(durationMillis = if (playing) 120 else 600),
        label = "beatGlowScale"
    )
    val glowAlpha by animateFloatAsState(
        targetValue = targetGlowAlpha,
        animationSpec = tween(durationMillis = if (playing) 120 else 600),
        label = "beatGlowAlpha"
    )

    val brush = remember(palette) {
        Brush.radialGradient(listOf(palette.accent, palette.primary.copy(alpha = 0.4f), Color.Transparent))
    }
    Box(
        Modifier
            .size(AuraDimens.PlayerCoverDiameter + 36.dp)
            .graphicsLayer {
                scaleX = glowScale
                scaleY = glowScale
                alpha = glowAlpha
            }
            .background(brush, CircleShape)
    )
}
