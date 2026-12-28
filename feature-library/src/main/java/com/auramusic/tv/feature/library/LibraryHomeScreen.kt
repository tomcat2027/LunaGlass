package com.auramusic.tv.feature.library

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.auramusic.tv.core.audio.model.AudioTrack
import com.auramusic.tv.core.data.db.AlbumSummary
import com.auramusic.tv.core.data.db.SourceEntity
import com.auramusic.tv.core.design.components.GlassStyle
import com.auramusic.tv.core.design.components.GlassSurface
import com.auramusic.tv.core.design.components.auraSpringFocus
import com.auramusic.tv.core.design.theme.AuraColors
import com.auramusic.tv.core.design.theme.LocalAuraTypography

private val LOSSLESS_FORMATS = setOf("FLAC", "DSD", "DSF", "DFF", "ALAC", "WAV", "APE", "AIFF", "WV")

/**
 * Daily home screen:
 * - Adaptive editorial hero row with icon medallions & ambient vinyl motifs
 * - Adaptive multi-source filter pills (auto-hidden in single-source mode)
 * - Editorial section header + 6-column optical glass album gallery with Album Detail Track Picker
 */
@Composable
fun LibraryHomeScreen(
    albums: List<AlbumSummary>,
    sources: List<SourceEntity>,
    isMultiSourceMode: Boolean,
    selectedSourceId: String?,
    canContinueListening: Boolean,
    selectedAlbum: AlbumSummary?,
    selectedAlbumTracks: List<AudioTrack>,
    accentColor: Color,
    onSelectSourceFilter: (String?) -> Unit,
    onContinueListening: () -> Unit,
    onRandomWalk: () -> Unit,
    onAlbumFocused: (AlbumSummary) -> Unit,
    onAlbumClick: (AlbumSummary) -> Unit,
    onCloseAlbumDetail: () -> Unit,
    onPlayAlbumTracks: (List<AudioTrack>, Int) -> Unit,
    onOpenSettings: () -> Unit = {},
    onTopCapsuleVisibilityChange: (Boolean) -> Unit,
    contentFocusRequester: FocusRequester = remember { FocusRequester() }
) {
    val gridState = rememberLazyGridState()
    val initialFocus = contentFocusRequester
    val typography = LocalAuraTypography.current

    val isAtTop by remember {
        derivedStateOf { gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset < 60 }
    }
    LaunchedEffect(isAtTop, selectedAlbum) {
        onTopCapsuleVisibilityChange(isAtTop && selectedAlbum == null)
    }

    BackHandler(enabled = selectedAlbum != null) {
        onCloseAlbumDetail()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(6),
            contentPadding = PaddingValues(top = 68.dp, bottom = 48.dp, start = 14.dp, end = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithContent {
                    drawContent()
                    val fadePx = 28.dp.toPx()
                    val ratio = (fadePx / size.height).coerceIn(0.03f, 0.12f)
                    drawRect(
                        brush = Brush.verticalGradient(
                            0f to Color.Transparent,
                            ratio to Color.Black,
                            (1f - ratio) to Color.Black,
                            1f to Color.Transparent
                        ),
                        blendMode = BlendMode.DstIn
                    )
                }
                .focusProperties { canFocus = selectedAlbum == null }
        ) {
            if (albums.isNotEmpty()) {
                // Row 1: Editorial Hero Action Cards
                if (canContinueListening) {
                    item(span = { GridItemSpan(3) }) {
                        HeroStartCard(
                            eyebrow = "RESUME SESSION",
                            title = "继续聆听",
                            subtitle = "接续上次客厅黑胶队列与断点进度",
                            icon = Icons.Rounded.PlayArrow,
                            gradient = listOf(Color(0xFF1F3E61), Color(0xFF111C2D)),
                            accentOrb = Color(0xFF4CA2E8),
                            glowColor = accentColor,
                            modifier = Modifier.focusRequester(initialFocus),
                            onClick = onContinueListening
                        )
                    }
                    item(span = { GridItemSpan(3) }) {
                        HeroStartCard(
                            eyebrow = "HI-FI DISCOVERY",
                            title = "随机漫步",
                            subtitle = "一键全库无损随机起播",
                            icon = Icons.Rounded.Shuffle,
                            gradient = listOf(Color(0xFF462452), Color(0xFF1A1226)),
                            accentOrb = Color(0xFFC56CE6),
                            glowColor = accentColor,
                            onClick = onRandomWalk
                        )
                    }
                } else {
                    item(span = { GridItemSpan(6) }) {
                        HeroStartCard(
                            eyebrow = "HI-FI DISCOVERY",
                            title = "随机漫步",
                            subtitle = "一键全库无损随机起播 · 点击下方专辑可浏览全部曲目并点播",
                            icon = Icons.Rounded.Shuffle,
                            gradient = listOf(Color(0xFF462452), Color(0xFF1A1226)),
                            accentOrb = Color(0xFFC56CE6),
                            glowColor = accentColor,
                            height = 100.dp,
                            modifier = Modifier.focusRequester(initialFocus),
                            onClick = onRandomWalk
                        )
                    }
                }
            }

            // Adaptive Multi-Source Filter Pills (hidden when <= 1 source)
            if (isMultiSourceMode) {
                item(span = { GridItemSpan(6) }) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        SourceFilterChip(
                            label = "全部音源",
                            selected = selectedSourceId == null,
                            glowColor = accentColor,
                            onClick = { onSelectSourceFilter(null) }
                        )
                        sources.forEach { src ->
                            SourceFilterChip(
                                label = src.name,
                                selected = selectedSourceId == src.id,
                                glowColor = accentColor,
                                onClick = { onSelectSourceFilter(src.id) }
                            )
                        }
                    }
                }
            }

            if (albums.isEmpty()) {
                item(span = { GridItemSpan(6) }) {
                    EmptyLibraryCard(
                        hasAnySources = sources.isNotEmpty(),
                        accentColor = accentColor,
                        buttonFocusRequester = initialFocus,
                        onOpenSettings = onOpenSettings
                    )
                }
            } else {
                // Editorial Section Header
                item(span = { GridItemSpan(6) }) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "私人唱片架",
                                style = typography.listTitle.copy(fontWeight = FontWeight.SemiBold),
                                color = AuraColors.TextPrimary
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color.White.copy(alpha = 0.09f))
                                    .padding(horizontal = 10.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "${albums.size} 张专辑",
                                    style = typography.microBadge,
                                    color = AuraColors.TextSecondary
                                )
                            }
                        }
                    }
                }

                // 6-column Optical Glass Album Art Gallery Grid
                items(albums, key = { "${it.album}_${it.artist}" }) { album ->
                    AlbumGalleryCard(
                        album = album,
                        showSourceBadge = isMultiSourceMode,
                        glowColor = accentColor,
                        onFocused = { onAlbumFocused(album) },
                        onClick = { onAlbumClick(album) }
                    )
                }
            }
        }

        // Album Detail Track Picker Overlay (Focus Trap)
        AnimatedVisibility(
            visible = selectedAlbum != null,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(160))
        ) {
            selectedAlbum?.let { album ->
                AlbumDetailOverlay(
                    album = album,
                    tracks = selectedAlbumTracks,
                    accentColor = accentColor,
                    onPlayFromIndex = { idx -> onPlayAlbumTracks(selectedAlbumTracks, idx) },
                    onClose = onCloseAlbumDetail
                )
            }
        }
    }
}

@Composable
private fun AlbumDetailOverlay(
    album: AlbumSummary,
    tracks: List<AudioTrack>,
    accentColor: Color,
    onPlayFromIndex: (Int) -> Unit,
    onClose: () -> Unit
) {
    val typography = LocalAuraTypography.current
    val playAllFocus = remember { FocusRequester() }
    val isLossless = album.codec.uppercase() in LOSSLESS_FORMATS

    LaunchedEffect(album) {
        runCatching { playAllFocus.requestFocus() }
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xD605070B)),
            contentAlignment = Alignment.Center
        ) {
            GlassSurface(
                style = GlassStyle.Drawer,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .fillMaxWidth(0.84f)
                    .fillMaxHeight(0.80f)
            ) {
            Row(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                horizontalArrangement = Arrangement.spacedBy(26.dp)
            ) {
                // Left Album Info Column with Peeking Vinyl Motif
                Column(
                    modifier = Modifier.width(220.dp).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier.size(width = 176.dp, height = 140.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        // Peeking Vinyl Disc
                        Canvas(
                            modifier = Modifier
                                .size(122.dp)
                                .align(Alignment.CenterEnd)
                        ) {
                            drawCircle(color = Color(0xFF141820))
                            drawCircle(
                                color = Color.White.copy(alpha = 0.08f),
                                radius = size.minDimension * 0.42f,
                                style = Stroke(width = 1.dp.toPx())
                            )
                            drawCircle(
                                color = Color.White.copy(alpha = 0.06f),
                                radius = size.minDimension * 0.30f,
                                style = Stroke(width = 1.dp.toPx())
                            )
                            drawCircle(color = accentColor.copy(alpha = 0.55f), radius = 16.dp.toPx())
                            drawCircle(color = AuraColors.DeepBackdrop, radius = 4.dp.toPx())
                        }

                        // Album Sleeve
                        Box(
                            modifier = Modifier
                                .size(140.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color.White.copy(alpha = 0.10f))
                                .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(14.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (album.coverUri != null) {
                                AsyncImage(
                                    model = album.coverUri,
                                    contentDescription = album.album,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Album,
                                    contentDescription = null,
                                    tint = AuraColors.TextSecondary,
                                    modifier = Modifier.size(48.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(2.dp))

                    Text(
                        text = album.album,
                        style = typography.titleLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = album.artist,
                        style = typography.subtitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (isLossless) AuraColors.HiResGoldBg else Color.White.copy(alpha = 0.08f))
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = album.codec,
                                style = typography.microBadge,
                                color = if (isLossless) AuraColors.HiResGold else AuraColors.TextSecondary
                            )
                        }
                        Text(
                            text = "${tracks.size.coerceAtLeast(album.trackCount)} 首曲目",
                            style = typography.microBadge
                        )
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(playAllFocus)
                            .auraSpringFocus(Color.White, focusedScale = 1.04f, cornerRadius = 12.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.92f))
                            .clickable { if (tracks.isNotEmpty()) onPlayFromIndex(0) }
                            .padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = AuraColors.DeepBackdrop,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "播放整张专辑",
                            style = typography.listTitle.copy(fontWeight = FontWeight.SemiBold),
                            color = AuraColors.DeepBackdrop
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .auraSpringFocus(Color.White, focusedScale = 1.04f, cornerRadius = 12.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.09f))
                            .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
                            .clickable(onClick = onClose)
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("返回曲库", style = typography.microBadge, color = AuraColors.TextSecondary)
                    }
                }

                // Right Scrollable Track Picker
                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    Text(
                        text = "专辑曲目 · 按 OK 键立即点播",
                        style = typography.microBadge,
                        color = AuraColors.TextSecondary,
                        modifier = Modifier.padding(bottom = 10.dp)
                    )
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(vertical = 4.dp, horizontal = 4.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        itemsIndexed(tracks, key = { _, t -> t.id }) { idx, track ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .auraSpringFocus(accentColor, focusedScale = 1.02f, cornerRadius = 12.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White.copy(alpha = 0.06f))
                                    .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(12.dp))
                                    .clickable { onPlayFromIndex(idx) }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                Text(
                                    text = "%02d".format(idx + 1),
                                    style = typography.microBadge,
                                    color = AuraColors.TextSecondary
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = track.title,
                                        style = typography.listTitle,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${track.artist} · ${track.qualityBadge}",
                                        style = typography.microBadge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = formatDuration(track.durationMs),
                                    style = typography.microBadge,
                                    color = AuraColors.TextSecondary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

private fun formatDuration(ms: Long): String {
    if (ms <= 0L) return ""
    val sec = ms / 1000L
    return "%d:%02d".format(sec / 60, sec % 60)
}

@Composable
private fun EmptyLibraryCard(
    hasAnySources: Boolean,
    accentColor: Color,
    buttonFocusRequester: FocusRequester,
    onOpenSettings: () -> Unit
) {
    val typography = LocalAuraTypography.current
    GlassSurface(
        style = GlassStyle.Drawer,
        shape = RoundedCornerShape(22.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp, vertical = 26.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (hasAnySources) "当前暂无可播放曲目" else "曲库暂无音乐",
                    style = typography.titleLarge
                )
                Text(
                    text = if (hasAnySources) {
                        "所选音源暂无音频或仍在扫描中，可前往「设置 → 数据源与曲库」刷新或添加新音源"
                    } else {
                        "前往「设置 → 数据源与曲库」扫描本地 / U 盘，或用手机扫码添加 SMB / WebDAV / Navidrome"
                    },
                    style = typography.subtitle
                )
            }
            Spacer(modifier = Modifier.width(24.dp))
            Box(
                modifier = Modifier
                    .focusRequester(buttonFocusRequester)
                    .auraSpringFocus(accentColor, focusedScale = 1.05f, cornerRadius = 14.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.90f))
                    .clickable(onClick = onOpenSettings)
                    .padding(horizontal = 24.dp, vertical = 12.dp)
            ) {
                Text(
                    text = if (hasAnySources) "前往管理音源" else "前往添加音源",
                    style = typography.listTitle.copy(fontWeight = FontWeight.SemiBold),
                    color = AuraColors.DeepBackdrop
                )
            }
        }
    }
}

@Composable
private fun HeroStartCard(
    eyebrow: String,
    title: String,
    subtitle: String,
    icon: ImageVector,
    gradient: List<Color>,
    accentOrb: Color,
    glowColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: androidx.compose.ui.unit.Dp = 100.dp
) {
    val typography = LocalAuraTypography.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .auraSpringFocus(glowColor = glowColor, focusedScale = 1.028f, cornerRadius = 20.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Brush.horizontalGradient(gradient))
            .drawBehind {
                // Soft ambient light orb + subtle vinyl arc motif on the right
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(accentOrb.copy(alpha = 0.34f), Color.Transparent),
                        center = Offset(size.width * 0.88f, size.height * 0.5f),
                        radius = size.height * 1.15f
                    )
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.06f),
                    radius = size.height * 0.72f,
                    center = Offset(size.width * 0.92f, size.height * 0.52f),
                    style = Stroke(width = 1.dp.toPx())
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.04f),
                    radius = size.height * 0.46f,
                    center = Offset(size.width * 0.92f, size.height * 0.52f),
                    style = Stroke(width = 1.dp.toPx())
                )
            }
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.06f))
                ),
                shape = RoundedCornerShape(20.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 14.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.14f))
                    .border(1.dp, Color.White.copy(alpha = 0.24f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(24.dp)
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = eyebrow,
                    style = typography.eyebrow,
                    color = Color.White.copy(alpha = 0.56f)
                )
                Text(text = title, style = typography.titleLarge)
                Text(
                    text = subtitle,
                    style = typography.subtitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun SourceFilterChip(
    label: String,
    selected: Boolean,
    glowColor: Color,
    onClick: () -> Unit
) {
    val typography = LocalAuraTypography.current
    GlassSurface(
        style = GlassStyle.Pill,
        shape = RoundedCornerShape(999.dp),
        modifier = Modifier
            .auraSpringFocus(glowColor, focusedScale = 1.05f, cornerRadius = 999.dp)
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .background(if (selected) Color.White.copy(alpha = 0.22f) else Color.Transparent)
                .padding(horizontal = 16.dp, vertical = 6.dp)
        ) {
            Text(
                text = label,
                style = typography.microBadge,
                color = if (selected) AuraColors.TextPrimary else AuraColors.TextSecondary
            )
        }
    }
}

@Composable
private fun AlbumGalleryCard(
    album: AlbumSummary,
    showSourceBadge: Boolean,
    glowColor: Color,
    onFocused: () -> Unit,
    onClick: () -> Unit
) {
    val typography = LocalAuraTypography.current
    var isFocused by remember { mutableStateOf(false) }
    val isLossless = album.codec.uppercase() in LOSSLESS_FORMATS
    val titleColor by animateColorAsState(
        targetValue = if (isFocused) Color.White else AuraColors.TextListTitle,
        animationSpec = tween(160),
        label = "albumTitleColor"
    )

    Column(
        modifier = Modifier.fillMaxWidth()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .onFocusChanged { isFocused = it.isFocused }
                .auraSpringFocus(
                    glowColor = glowColor,
                    focusedScale = 1.06f,
                    cornerRadius = 15.dp,
                    onFocused = onFocused
                )
                .clip(RoundedCornerShape(15.dp))
                .background(Color.White.copy(alpha = 0.08f))
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(15.dp))
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            if (album.coverUri != null) {
                val context = LocalContext.current
                val thumbRequest = remember(album.coverUri) {
                    ImageRequest.Builder(context)
                        .data(album.coverUri)
                        .size(400)
                        .build()
                }
                AsyncImage(
                    model = thumbRequest,
                    contentDescription = album.album,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Album,
                    contentDescription = null,
                    tint = AuraColors.TextSecondary.copy(alpha = 0.6f),
                    modifier = Modifier.size(42.dp)
                )
            }

            // Soft bottom scrim so badge is always legible over bright covers
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.52f))
                        )
                    )
            )

            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(7.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(AuraColors.DeepBackdrop.copy(alpha = 0.78f))
                    .border(
                        width = 0.75.dp,
                        color = if (isLossless) AuraColors.HiResGold.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(6.dp)
                    )
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                val badge = if (showSourceBadge) "${album.codec} · ${album.sourceType}" else album.codec
                Text(
                    text = badge,
                    style = typography.microBadge,
                    color = if (isLossless) AuraColors.HiResGold else AuraColors.TextBadge
                )
            }
        }

        Spacer(modifier = Modifier.height(9.dp))
        Text(
            text = album.album,
            style = typography.listTitle.copy(
                fontWeight = if (isFocused) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = titleColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = album.artist,
            style = typography.subtitle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
