package com.auramusic.tv.feature.player

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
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
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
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
import com.auramusic.tv.core.audio.model.PlaybackState
import com.auramusic.tv.core.audio.model.RepeatMode
import com.auramusic.tv.core.design.components.AmbientBackground
import com.auramusic.tv.core.design.components.AmbientPalette
import com.auramusic.tv.core.design.components.GlassStyle
import com.auramusic.tv.core.design.components.GlassSurface
import com.auramusic.tv.core.design.components.auraSpringFocus
import com.auramusic.tv.core.design.components.extractAmbientPalette
import com.auramusic.tv.core.design.theme.AuraColors
import com.auramusic.tv.core.design.theme.AuraDimens
import com.auramusic.tv.core.design.theme.LocalAuraTypography
import com.auramusic.tv.core.design.theme.LocalPerformanceMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

private val LOSSLESS_CODECS = setOf("FLAC", "DSD", "DSF", "DFF", "ALAC", "WAV", "APE", "AIFF", "WV")

@OptIn(ExperimentalFoundationApi::class)
@UnstableApi
@Composable
fun NowPlayingScreen(
    onBackToLibrary: () -> Unit,
    viewModel: PlayerViewModel = hiltViewModel()
) {
    val live = viewModel.playbackState.collectAsState()
    // Read the fast-changing position only in the draw phase, isolated time badge, and key handlers.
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
    var focusedControlHint by remember { mutableStateOf<String?>(null) }

    // Smooth 33⅓ RPM vinyl rotation angle (read only inside graphicsLayer -> zero recomposition)
    var vinylRotationDeg by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(state.isPlaying, performanceMode) {
        if (!state.isPlaying || performanceMode) return@LaunchedEffect
        var lastNanos = 0L
        while (isActive) {
            withFrameNanos { nowNanos ->
                if (lastNanos != 0L) {
                    val deltaSec = (nowNanos - lastNanos) / 1_000_000_000f
                    // Gentle 18 deg/sec (~3 RPM visual cadence, tranquil & readable on 4K TVs)
                    vinylRotationDeg = (vinylRotationDeg + deltaSec * 18f) % 360f
                }
                lastNanos = nowNanos
            }
        }
    }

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
        targetValue = if (isImmersive) 1.07f else 1.0f,
        animationSpec = tween(durationMillis = 600, easing = FastOutSlowInEasing),
        label = "immersiveCoverScale"
    )
    val coverOffsetY by animateDpAsState(
        targetValue = if (isImmersive) 12.dp else 0.dp,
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
    val isLossless = state.currentTrack?.codec?.uppercase() in LOSSLESS_CODECS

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
                // Split Stage: Left 42% Optical Vinyl + Right 54% Fluid Lyrics
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = if (isImmersive) 0.dp else 74.dp),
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
                            modifier = Modifier.size(AuraDimens.PlayerRingDiameter + 14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            BeatGlow(viewModel, palette, glowEnabled, state.isPlaying)

                            // Circular Progress Ring with Luminous Head Dot
                            Canvas(modifier = Modifier.size(AuraDimens.PlayerRingDiameter)) {
                                val strokePx = AuraDimens.PlayerRingStroke.toPx()
                                val progress = live.value.progress.coerceIn(0f, 1f)
                                drawCircle(
                                    color = Color.White.copy(alpha = 0.10f),
                                    style = Stroke(width = strokePx)
                                )
                                if (progress > 0.002f) {
                                    val sweep = progress * 360f
                                    drawArc(
                                        brush = Brush.sweepGradient(
                                            colors = listOf(
                                                palette.accent.copy(alpha = 0.85f),
                                                Color.White.copy(alpha = 0.95f),
                                                palette.accent.copy(alpha = 0.85f)
                                            )
                                        ),
                                        startAngle = -90f,
                                        sweepAngle = sweep,
                                        useCenter = false,
                                        style = Stroke(width = strokePx, cap = StrokeCap.Round)
                                    )
                                    // Glowing head indicator dot
                                    val angleRad = ((-90f + sweep) * PI / 180.0)
                                    val r = (size.minDimension - strokePx) / 2f
                                    val dotX = center.x + (r * cos(angleRad)).toFloat()
                                    val dotY = center.y + (r * sin(angleRad)).toFloat()
                                    drawCircle(
                                        color = Color.White.copy(alpha = 0.35f),
                                        radius = strokePx * 1.9f,
                                        center = Offset(dotX, dotY)
                                    )
                                    drawCircle(
                                        color = Color.White,
                                        radius = strokePx * 0.95f,
                                        center = Offset(dotX, dotY)
                                    )
                                }
                            }

                            // Spinning Vinyl Artwork Disc
                            Box(
                                modifier = Modifier
                                    .size(AuraDimens.PlayerCoverDiameter)
                                    .graphicsLayer { rotationZ = vinylRotationDeg }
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
                                    Icon(
                                        imageVector = Icons.Rounded.Album,
                                        contentDescription = null,
                                        tint = AuraColors.TextPrimary.copy(alpha = 0.55f),
                                        modifier = Modifier.size(84.dp)
                                    )
                                }

                                // Subtle concentric vinyl micro-grooves rotating with the disc
                                if (!performanceMode) {
                                    Canvas(modifier = Modifier.fillMaxSize()) {
                                        val maxR = size.minDimension / 2f
                                        val ringRatios = floatArrayOf(0.94f, 0.86f, 0.78f, 0.70f, 0.62f)
                                        for (ratio in ringRatios) {
                                            drawCircle(
                                                color = Color.White.copy(alpha = 0.045f),
                                                radius = maxR * ratio,
                                                style = Stroke(width = 0.8.dp.toPx())
                                            )
                                        }
                                    }
                                }
                            }

                            // Stationary optical glass sheen & center spindle ring (does NOT spin)
                            if (!performanceMode) {
                                Canvas(
                                    modifier = Modifier
                                        .size(AuraDimens.PlayerCoverDiameter)
                                        .clip(CircleShape)
                                ) {
                                    // Diagonal specular light reflection across the spinning vinyl
                                    drawCircle(
                                        brush = Brush.linearGradient(
                                            colors = listOf(
                                                Color.White.copy(alpha = 0.14f),
                                                Color.Transparent,
                                                Color.Transparent,
                                                Color.White.copy(alpha = 0.07f)
                                            ),
                                            start = Offset(0f, 0f),
                                            end = Offset(size.width, size.height)
                                        )
                                    )
                                    // Outer bevel ring
                                    drawCircle(
                                        color = Color.White.copy(alpha = 0.16f),
                                        style = Stroke(width = 1.dp.toPx())
                                    )
                                    // Subtle center vinyl spindle hole ring
                                    drawCircle(
                                        color = Color.Black.copy(alpha = 0.42f),
                                        radius = 12.dp.toPx()
                                    )
                                    drawCircle(
                                        color = Color.White.copy(alpha = 0.24f),
                                        radius = 12.dp.toPx(),
                                        style = Stroke(width = 1.2.dp.toPx())
                                    )
                                    drawCircle(
                                        color = AuraColors.DeepBackdrop,
                                        radius = 4.5.dp.toPx()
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
                                .fillMaxWidth(0.92f)
                                .basicMarquee()
                        )

                        Spacer(modifier = Modifier.height(4.dp))

                        Text(
                            text = buildString {
                                append(state.currentTrack?.artist ?: "露娜唱片")
                                val albumName = state.currentTrack?.album
                                if (!albumName.isNullOrBlank() && albumName != state.currentTrack?.title) {
                                    append(" · ")
                                    append(albumName)
                                }
                            },
                            style = typography.subtitle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(0.88f)
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        // Hi-Res Quality Badge + Isolated Live Time Readout
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            GlassSurface(
                                style = GlassStyle.Pill,
                                shape = RoundedCornerShape(999.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (isLossless) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(AuraColors.HiResGold)
                                        )
                                    }
                                    Text(
                                        text = seekOverlayText ?: (state.currentTrack?.qualityBadge ?: "FLAC · 24bit/96kHz"),
                                        style = typography.microBadge,
                                        color = if (seekOverlayText != null) {
                                            AuraColors.TextPrimary
                                        } else if (isLossless) {
                                            AuraColors.HiResGold
                                        } else {
                                            AuraColors.TextBadge
                                        }
                                    )
                                }
                            }

                            if (!isImmersive && seekOverlayText == null) {
                                LiveProgressTimePill(live = live)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.width(28.dp))

                    // Right 54% Synced Lyrics Area with 48dp Fading Edge & Smooth Animated Emphasis
                    Box(
                        modifier = Modifier
                            .weight(0.54f)
                            .fillMaxHeight(0.84f)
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
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.padding(horizontal = 24.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(52.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.08f))
                                        .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.GraphicEq,
                                        contentDescription = null,
                                        tint = palette.accent.copy(alpha = 0.9f),
                                        modifier = Modifier.size(26.dp)
                                    )
                                }
                                Text(
                                    text = "纯音乐 · 静享母带黑胶氛围",
                                    style = typography.titleLarge.copy(color = AuraColors.TextPrimary.copy(alpha = 0.85f)),
                                    textAlign = TextAlign.Center
                                )
                                Text(
                                    text = state.currentTrack?.album?.takeIf { it.isNotBlank() }
                                        ?: "按遥控器菜单键可切换音效或查看队列",
                                    style = typography.subtitle,
                                    textAlign = TextAlign.Center
                                )
                            }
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
                                verticalArrangement = Arrangement.spacedBy(20.dp),
                                modifier = Modifier.fillMaxSize().padding(vertical = 48.dp)
                            ) {
                                itemsIndexed(lyrics) { idx, line ->
                                    val distance = abs(idx - activeLyricIndex)
                                    val isCurrent = distance == 0
                                    val targetAlpha = when (distance) {
                                        0 -> 1f
                                        1 -> 0.50f
                                        2 -> 0.28f
                                        else -> 0.16f
                                    }
                                    val animAlpha by animateFloatAsState(
                                        targetValue = targetAlpha,
                                        animationSpec = tween(280, easing = FastOutSlowInEasing),
                                        label = "lyricAlpha"
                                    )
                                    val animScale by animateFloatAsState(
                                        targetValue = if (isCurrent) 1.0f else 0.95f,
                                        animationSpec = spring(dampingRatio = 0.82f, stiffness = 380f),
                                        label = "lyricScale"
                                    )
                                    val baseStyle = if (isCurrent) typography.lyricFocus else typography.lyricNear

                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .graphicsLayer {
                                                alpha = animAlpha
                                                scaleX = animScale
                                                scaleY = animScale
                                                transformOrigin = TransformOrigin(0f, 0.5f)
                                            }
                                    ) {
                                        Text(
                                            text = line.text,
                                            style = baseStyle.copy(color = AuraColors.TextPrimary)
                                        )
                                        if (!line.secondaryText.isNullOrBlank()) {
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = line.secondaryText.orEmpty(),
                                                style = typography.subtitle.copy(
                                                    color = AuraColors.TextPrimary.copy(alpha = 0.72f)
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Floating Control Dock with Contextual Action Label
                AnimatedVisibility(
                    visible = !isImmersive && !isDrawerOpen,
                    enter = fadeIn(tween(220)),
                    exit = fadeOut(tween(350)),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 2.dp)
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (!focusedControlHint.isNullOrBlank()) {
                            Text(
                                text = focusedControlHint.orEmpty(),
                                style = typography.microBadge,
                                color = AuraColors.TextSecondary
                            )
                        }

                        GlassSurface(
                            style = GlassStyle.Pill,
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.height(AuraDimens.ControlPillHeight)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .padding(horizontal = 20.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                val shuffleLabel = if (state.shuffleEnabled) "随机播放 · 已开启" else "随机播放 · 已关闭"
                                val repeatLabel = when (state.repeatMode) {
                                    RepeatMode.OFF -> "循环模式 · 顺序播放"
                                    RepeatMode.ALL -> "循环模式 · 列表循环"
                                    RepeatMode.ONE -> "循环模式 · 单曲循环"
                                }
                                val favLabel = if (state.currentTrack?.isFavorite == true) "取消收藏" else "收藏当前曲目"

                                ControlPillButton(
                                    icon = Icons.Rounded.Shuffle,
                                    label = shuffleLabel,
                                    glowColor = palette.accent,
                                    isHighlighted = state.shuffleEnabled,
                                    onFocused = { focusedControlHint = shuffleLabel },
                                    onClick = { viewModel.playbackEngine.toggleShuffle() }
                                )
                                ControlPillButton(
                                    icon = if (state.repeatMode == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                                    label = repeatLabel,
                                    glowColor = palette.accent,
                                    isHighlighted = state.repeatMode != RepeatMode.OFF,
                                    onFocused = { focusedControlHint = repeatLabel },
                                    onClick = { viewModel.playbackEngine.cycleRepeatMode() }
                                )
                                ControlPillButton(
                                    icon = Icons.Rounded.SkipPrevious,
                                    label = "上一曲",
                                    glowColor = palette.accent,
                                    onFocused = { focusedControlHint = "上一曲" },
                                    onClick = { viewModel.playbackEngine.previous() }
                                )
                                ControlPillButton(
                                    icon = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    label = if (state.isPlaying) "暂停播放" else "继续播放",
                                    size = 46.dp,
                                    isPrimaryAction = true,
                                    glowColor = palette.accent,
                                    modifier = Modifier.focusRequester(playPauseFocus),
                                    onFocused = { focusedControlHint = if (state.isPlaying) "暂停播放" else "继续播放" },
                                    onClick = { viewModel.playbackEngine.togglePlayPause() }
                                )
                                ControlPillButton(
                                    icon = Icons.Rounded.SkipNext,
                                    label = "下一曲",
                                    glowColor = palette.accent,
                                    onFocused = { focusedControlHint = "下一曲" },
                                    onClick = { viewModel.playbackEngine.next() }
                                )
                                ControlPillButton(
                                    icon = if (state.currentTrack?.isFavorite == true) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                    label = favLabel,
                                    glowColor = if (state.currentTrack?.isFavorite == true) Color(0xFFFF6B81) else palette.accent,
                                    isHighlighted = state.currentTrack?.isFavorite == true,
                                    activeTint = Color(0xFFFF7A8F),
                                    onFocused = { focusedControlHint = favLabel },
                                    onClick = { viewModel.toggleFavoriteCurrent() }
                                )
                                ControlPillButton(
                                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                                    label = "播放队列与音效",
                                    glowColor = palette.accent,
                                    onFocused = { focusedControlHint = "播放队列 · 音效 · 快捷设置" },
                                    onClick = { viewModel.openDrawer(PlayerDrawerTab.QUEUE) }
                                )
                            }
                        }
                    }
                }
            }

            // Unified Right Translucent Glass Drawer (Focus Trap + Smooth Slide-In)
            AnimatedVisibility(
                visible = isDrawerOpen,
                enter = fadeIn(tween(220)) + slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { it / 4 },
                exit = fadeOut(tween(180)) + slideOutHorizontally(tween(200)) { it / 4 }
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
private fun LiveProgressTimePill(live: State<PlaybackState>) {
    val typography = LocalAuraTypography.current
    val currentSec by remember(live) { derivedStateOf { (live.value.positionMs / 1000L).coerceAtLeast(0L) } }
    val totalSec by remember(live) { derivedStateOf { (live.value.durationMs / 1000L).coerceAtLeast(0L) } }
    if (totalSec <= 0L) return

    GlassSurface(
        style = GlassStyle.Pill,
        shape = RoundedCornerShape(999.dp)
    ) {
        Text(
            text = "${formatSeconds(currentSec)} / ${formatSeconds(totalSec)}",
            style = typography.microBadge,
            color = AuraColors.TextSecondary,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun ControlPillButton(
    icon: ImageVector,
    label: String,
    glowColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    isPrimaryAction: Boolean = false,
    isHighlighted: Boolean = false,
    activeTint: Color = AuraColors.TextPrimary,
    onFocused: (() -> Unit)? = null
) {
    val bgColor by animateColorAsState(
        targetValue = when {
            isPrimaryAction -> Color.White.copy(alpha = 0.94f)
            isHighlighted -> glowColor.copy(alpha = 0.34f)
            else -> Color.White.copy(alpha = 0.07f)
        },
        animationSpec = tween(180),
        label = "controlBg"
    )
    val iconTint = when {
        isPrimaryAction -> AuraColors.DeepBackdrop
        isHighlighted -> activeTint
        else -> AuraColors.TextPrimary.copy(alpha = 0.88f)
    }

    Box(
        modifier = modifier
            .size(size)
            .auraSpringFocus(
                glowColor = if (isPrimaryAction) Color.White else glowColor,
                focusedScale = if (isPrimaryAction) 1.10f else 1.13f,
                cornerRadius = 999.dp,
                shape = CircleShape,
                onFocused = onFocused
            )
            .clip(CircleShape)
            .background(bgColor)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = iconTint,
            modifier = Modifier.size(if (isPrimaryAction) 26.dp else 19.dp)
        )
        if (isHighlighted && !isPrimaryAction) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 3.dp)
                    .size(4.dp)
                    .clip(CircleShape)
                    .background(activeTint)
            )
        }
    }
}

private fun formatTime(ms: Long): String = formatSeconds((ms / 1000L).coerceAtLeast(0L))

private fun formatSeconds(sec: Long): String = "%d:%02d".format(sec / 60, sec % 60)

@UnstableApi
@Composable
private fun BeatGlow(viewModel: PlayerViewModel, palette: AmbientPalette, glowEnabled: Boolean, playing: Boolean) {
    val beatEnergy = if (glowEnabled && playing) viewModel.beatEnergy.collectAsState().value else 0f
    val targetGlowScale = if (glowEnabled && playing) 1.00f + (beatEnergy * 0.14f) else 1.00f
    val targetGlowAlpha = if (glowEnabled && playing) 0.28f + (beatEnergy * 0.32f) else 0.16f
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
        Brush.radialGradient(listOf(palette.accent, palette.primary.copy(alpha = 0.45f), Color.Transparent))
    }
    Box(
        Modifier
            .size(AuraDimens.PlayerCoverDiameter + 44.dp)
            .graphicsLayer {
                scaleX = glowScale
                scaleY = glowScale
                alpha = glowAlpha
            }
            .background(brush, CircleShape)
    )
}
