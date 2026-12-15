package com.auramusic.tv.feature.library

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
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

/**
 * Daily home screen:
 * - Adaptive hero row: hides "继续聆听" when there is no prior playback session
 * - Adaptive multi-source filter pills (auto-hidden in single-source mode)
 * - 6-column borderless album art gallery with click-to-open Album Detail Track Picker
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
            contentPadding = PaddingValues(top = 72.dp, bottom = 48.dp, start = 14.dp, end = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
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
                // Row 1: Adaptive hero row
                if (canContinueListening) {
                    item(span = { GridItemSpan(3) }) {
                        HeroStartCard(
                            title = "继续聆听",
                            subtitle = "接续上次客厅黑胶队列与断点进度",
                            gradient = listOf(Color(0xFF284B6E), Color(0xFF152233)),
                            glowColor = accentColor,
                            modifier = Modifier.focusRequester(initialFocus),
                            onClick = onContinueListening
                        )
                    }
                    item(span = { GridItemSpan(3) }) {
                        HeroStartCard(
                            title = "随机漫步",
                            subtitle = "一键全库无损随机起播",
                            gradient = listOf(Color(0xFF4F2B56), Color(0xFF1D1528)),
                            glowColor = accentColor,
                            onClick = onRandomWalk
                        )
                    }
                } else {
                    item(span = { GridItemSpan(6) }) {
                        HeroStartCard(
                            title = "随机漫步",
                            subtitle = "一键全库无损随机起播 · 点击下方专辑可查看全部曲目并点播",
                            gradient = listOf(Color(0xFF4F2B56), Color(0xFF1D1528)),
                            glowColor = accentColor,
                            height = 76.dp,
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
                // 6-column Borderless Album Art Gallery Grid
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

    LaunchedEffect(album) {
        runCatching { playAllFocus.requestFocus() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f)),
        contentAlignment = Alignment.Center
    ) {
        GlassSurface(
            style = GlassStyle.Drawer,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .fillMaxHeight(0.88f)
        ) {
            Row(
                modifier = Modifier.fillMaxSize().padding(20.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                // Left Album Info Column (sized cleanly for 960x540dp canvas with zero clipping)
                Column(
                    modifier = Modifier.width(210.dp).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(132.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White.copy(alpha = 0.10f)),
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
                            Text(
                                text = album.album.take(1).uppercase(),
                                style = typography.lyricFocus,
                                color = AuraColors.TextSecondary
                            )
                        }
                    }

                    Text(
                        text = album.album,
                        style = typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = album.artist,
                        style = typography.subtitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${tracks.size.coerceAtLeast(album.trackCount)} 首 · ${album.codec}",
                        style = typography.microBadge
                    )

                    Spacer(modifier = Modifier.weight(1f))

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(playAllFocus)
                            .auraSpringFocus(accentColor, focusedScale = 1.04f, cornerRadius = 12.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(accentColor.copy(alpha = 0.36f))
                            .clickable { if (tracks.isNotEmpty()) onPlayFromIndex(0) }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("播放整张专辑", style = typography.listTitle, color = AuraColors.TextPrimary)
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .auraSpringFocus(Color.White, focusedScale = 1.04f, cornerRadius = 12.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.10f))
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
                        text = "专辑曲目（按 OK 点播任意一首）",
                        style = typography.microBadge,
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
                                    .background(Color.White.copy(alpha = 0.07f))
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
                    .background(accentColor.copy(alpha = 0.36f))
                    .clickable(onClick = onOpenSettings)
                    .padding(horizontal = 24.dp, vertical = 12.dp)
            ) {
                Text(
                    text = if (hasAnySources) "前往管理音源" else "前往添加音源",
                    style = typography.listTitle,
                    color = AuraColors.TextPrimary
                )
            }
        }
    }
}

@Composable
private fun HeroStartCard(
    title: String,
    subtitle: String,
    gradient: List<Color>,
    glowColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: androidx.compose.ui.unit.Dp = 84.dp
) {
    val typography = LocalAuraTypography.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .auraSpringFocus(glowColor = glowColor, focusedScale = 1.03f, cornerRadius = 20.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Brush.horizontalGradient(gradient))
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 14.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text = title, style = typography.titleLarge)
            Text(text = subtitle, style = typography.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            .auraSpringFocus(glowColor, focusedScale = 1.06f, cornerRadius = 999.dp)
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
    Column(
        modifier = Modifier.fillMaxWidth()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .auraSpringFocus(
                    glowColor = glowColor,
                    focusedScale = 1.06f,
                    cornerRadius = 14.dp,
                    onFocused = onFocused
                )
                .clip(RoundedCornerShape(14.dp))
                .background(Color.White.copy(alpha = 0.08f))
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
                Text(
                    text = album.album.take(1).uppercase(),
                    style = typography.titleLarge,
                    color = AuraColors.TextSecondary
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(AuraColors.DeepBackdrop.copy(alpha = 0.72f))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                val badge = if (showSourceBadge) "${album.codec} · ${album.sourceType}" else album.codec
                Text(text = badge, style = typography.microBadge)
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = album.album,
            style = typography.listTitle,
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
