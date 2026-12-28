package com.auramusic.tv.feature.library

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.auramusic.tv.core.audio.model.AudioTrack
import com.auramusic.tv.core.data.db.PlaylistEntity
import com.auramusic.tv.core.data.db.SourceEntity
import com.auramusic.tv.core.design.components.GlassStyle
import com.auramusic.tv.core.design.components.GlassSurface
import com.auramusic.tv.core.design.components.auraSpringFocus
import com.auramusic.tv.core.design.theme.AuraColors
import com.auramusic.tv.core.design.theme.LocalAuraTypography

/**
 * Folder browser with breadcrumb navigation (全部音源 > 音源名 > 目录) + sequential folder playback.
 */
@Composable
fun FolderBrowserScreen(
    sources: List<SourceEntity>,
    activeSource: SourceEntity?,
    currentFolderPath: String?,
    folders: List<String>,
    tracks: List<AudioTrack>,
    accentColor: Color,
    onSelectSource: (SourceEntity) -> Unit,
    onSelectFolder: (String) -> Unit,
    onNavigateUp: () -> Unit,
    onPlayTracks: (List<AudioTrack>, Int) -> Unit
) {
    val typography = LocalAuraTypography.current
    val breadcrumb = buildString {
        append("全部音源")
        activeSource?.let { append(" > ${it.name}") }
        currentFolderPath?.let { append(" > $it") }
    }

    Column(modifier = Modifier.fillMaxSize().padding(top = 64.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = breadcrumb, style = typography.listTitle, color = AuraColors.TextSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (tracks.isNotEmpty()) {
                    GlassSurface(
                        style = GlassStyle.Pill,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier
                            .auraSpringFocus(accentColor, focusedScale = 1.06f, cornerRadius = 999.dp)
                            .clickable { onPlayTracks(tracks, 0) }
                    ) {
                        Text(
                            text = "顺序连播本目录 (${tracks.size})",
                            style = typography.microBadge,
                            color = AuraColors.TextPrimary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp)
                        )
                    }
                }
                if (activeSource != null) {
                    GlassSurface(
                        style = GlassStyle.Pill,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier
                            .auraSpringFocus(accentColor, focusedScale = 1.06f, cornerRadius = 999.dp)
                            .clickable(onClick = onNavigateUp)
                    ) {
                        Text(
                            text = "返回上级",
                            style = typography.microBadge,
                            color = AuraColors.TextPrimary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        if (activeSource == null && sources.isEmpty()) {
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("尚未接入本地或私有曲库音源", style = typography.titleLarge)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        "请前往顶部【设置 → 数据源与曲库】扫描 U 盘，或用手机扫码添加 SMB / WebDAV / Navidrome",
                        style = typography.subtitle
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                contentPadding = PaddingValues(top = 6.dp, bottom = 32.dp, start = 8.dp, end = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.weight(1f)
            ) {
                when {
                    activeSource == null -> {
                        items(sources, key = { it.id }) { src ->
                            FolderTile(
                                title = src.name,
                                subtitle = "${src.type} · ${src.trackCount} 首",
                                glowColor = accentColor,
                                onClick = { onSelectSource(src) }
                            )
                        }
                    }
                    currentFolderPath == null -> {
                        items(folders) { folder ->
                            FolderTile(
                                title = folder.substringAfterLast("/").ifBlank { "根目录" },
                                subtitle = folder,
                                glowColor = accentColor,
                                onClick = { onSelectFolder(folder) }
                            )
                        }
                    }
                    else -> {
                        itemsIndexed(tracks, key = { _, t -> t.id }) { idx, track ->
                            FolderTile(
                                title = track.title,
                                subtitle = "${track.artist} · ${track.codec}",
                                glowColor = accentColor,
                                onClick = { onPlayTracks(tracks, idx) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderTile(
    title: String,
    subtitle: String,
    glowColor: Color,
    onClick: () -> Unit
) {
    val typography = LocalAuraTypography.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .auraSpringFocus(glowColor, focusedScale = 1.04f, cornerRadius = 16.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(16.dp)
    ) {
        Text(text = title, style = typography.listTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(modifier = Modifier.height(4.dp))
        Text(text = subtitle, style = typography.microBadge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Recent playback tracks (top row with cover thumbnails) + custom playlists & favorites styled as vinyl sleeves (bottom row).
 */
@Composable
fun RecentAndPlaylistsScreen(
    recentTracks: List<AudioTrack>,
    favoriteTracks: List<AudioTrack>,
    playlists: List<PlaylistEntity>,
    accentColor: Color,
    onPlayTrackList: (List<AudioTrack>, Int) -> Unit,
    onPlayPlaylist: (String) -> Unit,
    onDeletePlaylist: (String) -> Unit = {},
    onShowHint: (String) -> Unit = {},
    contentFocusRequester: FocusRequester = remember { FocusRequester() }
) {
    val typography = LocalAuraTypography.current
    val context = LocalContext.current
    var pendingDelete by remember { mutableStateOf<PlaylistEntity?>(null) }

    BackHandler(enabled = pendingDelete != null) {
        pendingDelete = null
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 60.dp)
                .focusProperties { canFocus = pendingDelete == null },
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            val rowHorizontalPadding = 16.dp
            Text(
                "最近播放",
                style = typography.titleLarge,
                modifier = Modifier.padding(horizontal = rowHorizontalPadding)
            )
            if (recentTracks.isEmpty()) {
                Text(
                    "暂无播放记录，去曲库点播一首无损吧",
                    style = typography.subtitle,
                    modifier = Modifier.padding(horizontal = rowHorizontalPadding)
                )
            } else {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = rowHorizontalPadding, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    itemsIndexed(recentTracks, key = { _, t -> t.id }) { idx, track ->
                        Row(
                            modifier = Modifier
                                .size(width = 236.dp, height = 84.dp)
                                .then(if (idx == 0) Modifier.focusRequester(contentFocusRequester) else Modifier)
                                .auraSpringFocus(accentColor, focusedScale = 1.045f, cornerRadius = 16.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color.White.copy(alpha = 0.08f))
                                .border(1.dp, Color.White.copy(alpha = 0.11f), RoundedCornerShape(16.dp))
                                .clickable { onPlayTrackList(recentTracks, idx) }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(Color.White.copy(alpha = 0.09f))
                                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(11.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                if (track.coverUri != null) {
                                    val thumb = remember(track.coverUri) {
                                        ImageRequest.Builder(context)
                                            .data(track.coverUri)
                                            .size(160)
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
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(track.title, style = typography.listTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(track.artist, style = typography.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(track.codec, style = typography.microBadge, color = AuraColors.HiResGold)
                            }
                        }
                    }
                }
            }

            Text(
                "收藏与歌单",
                style = typography.titleLarge,
                modifier = Modifier.padding(horizontal = rowHorizontalPadding)
            )
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = rowHorizontalPadding, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                item {
                    VinylSleeveCard(
                        title = "我喜欢的音乐",
                        subtitle = "${favoriteTracks.size} 首收藏",
                        accentColor = accentColor,
                        modifier = if (recentTracks.isEmpty()) Modifier.focusRequester(contentFocusRequester) else Modifier,
                        onClick = {
                            if (favoriteTracks.isEmpty()) {
                                onShowHint("还没有收藏歌曲，在播放页按心形按钮即可收藏")
                            } else {
                                onPlayTrackList(favoriteTracks, 0)
                            }
                        }
                    )
                }
                items(playlists, key = { it.id }) { pl ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        VinylSleeveCard(
                            title = pl.name,
                            subtitle = "自建歌单",
                            accentColor = accentColor,
                            onClick = { onPlayPlaylist(pl.id) }
                        )
                        Box(
                            modifier = Modifier
                                .auraSpringFocus(AuraColors.DangerAccent, focusedScale = 1.06f, cornerRadius = 10.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(AuraColors.DangerAccent.copy(alpha = 0.22f))
                                .clickable { pendingDelete = pl }
                                .padding(horizontal = 16.dp, vertical = 5.dp)
                        ) {
                            Text("删除歌单", style = typography.microBadge, color = AuraColors.TextPrimary)
                        }
                    }
                }
            }
        }

        pendingDelete?.let { pl ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xCC06080D)),
                contentAlignment = Alignment.Center
            ) {
                GlassSurface(
                    style = GlassStyle.Drawer,
                    shape = RoundedCornerShape(22.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(26.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text("确认删除歌单《${pl.name}》？", style = typography.titleLarge)
                        Text("仅删除歌单列表，不会删除原音频文件。", style = typography.subtitle)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Box(
                                modifier = Modifier
                                    .auraSpringFocus(Color.White, focusedScale = 1.06f, cornerRadius = 12.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White.copy(alpha = 0.16f))
                                    .clickable { pendingDelete = null }
                                    .padding(horizontal = 20.dp, vertical = 8.dp)
                            ) {
                                Text("取消", style = typography.listTitle)
                            }
                            Box(
                                modifier = Modifier
                                    .auraSpringFocus(AuraColors.DangerAccent, focusedScale = 1.06f, cornerRadius = 12.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(AuraColors.DangerAccent.copy(alpha = 0.34f))
                                    .clickable {
                                        onDeletePlaylist(pl.id)
                                        pendingDelete = null
                                    }
                                    .padding(horizontal = 20.dp, vertical = 8.dp)
                            ) {
                                Text("确认删除", style = typography.listTitle)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VinylSleeveCard(
    title: String,
    subtitle: String,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val typography = LocalAuraTypography.current
    Box(
        modifier = modifier
            .size(width = 204.dp, height = 148.dp)
            .auraSpringFocus(accentColor, focusedScale = 1.05f, cornerRadius = 18.dp)
            .clickable(onClick = onClick)
    ) {
        // Peeking realistic vinyl disc on the right
        Canvas(
            modifier = Modifier
                .size(122.dp)
                .align(Alignment.CenterEnd)
        ) {
            drawCircle(color = Color(0xFF141822))
            drawCircle(
                color = Color.White.copy(alpha = 0.08f),
                radius = size.minDimension * 0.44f,
                style = Stroke(width = 1.dp.toPx())
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.06f),
                radius = size.minDimension * 0.34f,
                style = Stroke(width = 1.dp.toPx())
            )
            drawCircle(
                color = accentColor.copy(alpha = 0.58f),
                radius = size.minDimension * 0.16f
            )
            drawCircle(
                color = AuraColors.DeepBackdrop,
                radius = 4.dp.toPx()
            )
        }
        // Glassmorphic Sleeve Cover
        Column(
            modifier = Modifier
                .size(width = 152.dp, height = 148.dp)
                .align(Alignment.CenterStart)
                .clip(RoundedCornerShape(16.dp))
                .background(
                    Brush.linearGradient(
                        listOf(
                            accentColor.copy(alpha = 0.48f),
                            Color(0xFF151B28)
                        )
                    )
                )
                .border(
                    width = 1.dp,
                    brush = Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.06f))
                    ),
                    shape = RoundedCornerShape(16.dp)
                )
                .padding(15.dp),
            verticalArrangement = Arrangement.Bottom
        ) {
            Text(title, style = typography.listTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(modifier = Modifier.height(4.dp))
            Text(subtitle, style = typography.microBadge, color = AuraColors.TextSecondary)
        }
    }
}
