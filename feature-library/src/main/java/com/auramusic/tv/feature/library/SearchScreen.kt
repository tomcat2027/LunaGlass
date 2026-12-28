package com.auramusic.tv.feature.library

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
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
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
import com.auramusic.tv.core.audio.model.AudioTrack
import com.auramusic.tv.core.design.components.GlassStyle
import com.auramusic.tv.core.design.components.GlassSurface
import com.auramusic.tv.core.design.components.QrCodeImage
import com.auramusic.tv.core.design.components.auraSpringFocus
import com.auramusic.tv.core.design.theme.AuraColors
import com.auramusic.tv.core.design.theme.LocalAuraTypography

private val SEARCH_KEY_ROWS = listOf(
    listOf("A", "B", "C", "D", "E", "F"),
    listOf("G", "H", "I", "J", "K", "L"),
    listOf("M", "N", "O", "P", "Q", "R"),
    listOf("S", "T", "U", "V", "W", "X"),
    listOf("Y", "Z", "0", "1", "2", "3"),
    listOf("4", "5", "6", "7", "8", "9")
)

/**
 * TV-native 2-column fast search screen:
 * - Left: Instant A–Z / 0–9 initial keypad (supports Chinese Pinyin initials & English word initials,
 *   zero system IME popups) + compact Phone Scan-to-Control QR card.
 * - Right: Real-time matched tracks list with album cover thumbnails ready for 1-click play.
 */
@Composable
fun SearchScreen(
    query: String,
    results: List<AudioTrack>,
    totalLibraryCount: Int,
    pairingUrl: String,
    accentColor: Color,
    keypadFocusRequester: FocusRequester = remember { FocusRequester() },
    onAppendChar: (String) -> Unit,
    onBackspace: () -> Unit,
    onClear: () -> Unit,
    onPlayResults: (List<AudioTrack>, Int) -> Unit
) {
    val typography = LocalAuraTypography.current
    val firstResultFocus = remember { FocusRequester() }
    val context = LocalContext.current

    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 56.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        // Left Column: Query Display + A-Z/0-9 Fast Keypad + Phone QR Control
        GlassSurface(
            style = GlassStyle.Drawer,
            shape = RoundedCornerShape(22.dp),
            modifier = Modifier
                .width(344.dp)
                .fillMaxHeight()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                // Query display pill with Search icon
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(11.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(11.dp))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = AuraColors.TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = query.ifBlank { "按首字母搜歌名 / 歌手" },
                        style = typography.listTitle,
                        color = if (query.isNotBlank()) AuraColors.TextPrimary else AuraColors.TextSecondary.copy(alpha = 0.65f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Backspace + Clear quick row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SearchActionKey(
                        label = "⌫ 退格",
                        glowColor = accentColor,
                        modifier = Modifier.weight(1f),
                        onClick = onBackspace
                    )
                    SearchActionKey(
                        label = "清空",
                        glowColor = AuraColors.DangerAccent,
                        modifier = Modifier.weight(1f),
                        onClick = onClear
                    )
                }

                // 6x6 A-Z / 0-9 tactile glass keypad (zero system keyboard popups)
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    SEARCH_KEY_ROWS.forEachIndexed { rowIdx, rowKeys ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            rowKeys.forEachIndexed { colIdx, key ->
                                val isFirstKey = rowIdx == 0 && colIdx == 0
                                val isRightEdge = colIdx == rowKeys.lastIndex
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(28.dp)
                                        .then(if (isFirstKey) Modifier.focusRequester(keypadFocusRequester) else Modifier)
                                        .then(
                                            if (isRightEdge && results.isNotEmpty()) {
                                                Modifier.focusProperties { right = firstResultFocus }
                                            } else {
                                                Modifier
                                            }
                                        )
                                        .auraSpringFocus(accentColor, focusedScale = 1.08f, cornerRadius = 8.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color.White.copy(alpha = 0.08f))
                                        .border(0.75.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(8.dp))
                                        .clickable { onAppendChar(key) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = key,
                                        style = typography.microBadge,
                                        color = AuraColors.TextPrimary
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                // Phone Scan-to-Search & Remote Control Card (fits cleanly with zero clipping)
                if (pairingUrl.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.05f))
                            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
                            .padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        QrCodeImage(content = pairingUrl, size = 62.dp)
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text("手机扫码搜歌与遥控", style = typography.microBadge, color = AuraColors.TextPrimary)
                            Text(
                                "微信 / 浏览器扫码，手机打字搜歌并直接推送到电视播放",
                                style = typography.microBadge,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // Right Column: Instant Live Search Results
        GlassSurface(
            style = GlassStyle.Drawer,
            shape = RoundedCornerShape(22.dp),
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 22.dp, vertical = 16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (query.isBlank()) {
                            "快捷选歌（共 $totalLibraryCount 首，支持拼音首字母如 ZJL / 英文词首）"
                        } else {
                            "搜索「$query」· 找到 ${results.size} 首"
                        },
                        style = typography.listTitle,
                        color = AuraColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                if (results.isEmpty()) {
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (query.isBlank()) {
                                Text("曲库暂无可搜索曲目", style = typography.titleLarge)
                                Text("请先前往「设置 → 数据源与曲库」扫描本地 / U 盘或添加网络音源", style = typography.subtitle)
                            } else {
                                Text("没有找到匹配「$query」的曲目", style = typography.titleLarge)
                                Text("可尝试输入拼音首字母（如 QT / ZJL）或扫码用手机全键盘搜索", style = typography.subtitle)
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(vertical = 4.dp, horizontal = 4.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        itemsIndexed(results, key = { _, t -> t.id }) { idx, track ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(if (idx == 0) Modifier.focusRequester(firstResultFocus) else Modifier)
                                    .auraSpringFocus(accentColor, focusedScale = 1.02f, cornerRadius = 12.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White.copy(alpha = 0.06f))
                                    .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(12.dp))
                                    .clickable { onPlayResults(results, idx) }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                // Mini album thumbnail
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color.White.copy(alpha = 0.08f)),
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
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = track.title,
                                        style = typography.listTitle,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${track.artist} · ${track.album} · ${track.codec}",
                                        style = typography.microBadge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = formatSearchDuration(track.durationMs),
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

@Composable
private fun SearchActionKey(
    label: String,
    glowColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val typography = LocalAuraTypography.current
    Box(
        modifier = modifier
            .height(28.dp)
            .auraSpringFocus(glowColor, focusedScale = 1.04f, cornerRadius = 8.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(glowColor.copy(alpha = 0.22f))
            .border(0.75.dp, glowColor.copy(alpha = 0.34f), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(text = label, style = typography.microBadge, color = AuraColors.TextPrimary)
    }
}

private fun formatSearchDuration(ms: Long): String {
    if (ms <= 0L) return ""
    val sec = ms / 1000L
    return "%d:%02d".format(sec / 60, sec % 60)
}
