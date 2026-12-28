package com.auramusic.tv.feature.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.media3.common.util.UnstableApi
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.auramusic.tv.core.design.components.AmbientBackground
import com.auramusic.tv.core.design.components.AmbientPalette
import com.auramusic.tv.core.design.components.GlassStyle
import com.auramusic.tv.core.design.components.GlassSurface
import com.auramusic.tv.core.design.components.QrCodeImage
import com.auramusic.tv.core.design.components.auraSpringFocus
import com.auramusic.tv.core.design.theme.AuraColors
import com.auramusic.tv.core.design.theme.AuraDimens
import com.auramusic.tv.core.design.theme.LocalAuraTypography
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val HubAmbientPalette = AmbientPalette(
    primary = Color(0xFF1E3E4E),
    secondary = Color(0xFF3F362E),
    accent = AuraColors.HiResGold
)

internal fun requiredAudioReadPermission(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

/**
 * Unified first-launch & empty-state hub:
 * - Overscan-safe margins (52dp / 32dp) so top status bar & bottom hints never clip on real TVs/projectors
 * - Runtime READ_MEDIA_AUDIO / READ_EXTERNAL_STORAGE request before scanning local & USB music
 * - Clean single-border focus highlight (zero double border, zero duplicate focusable node)
 */
@UnstableApi
@Composable
fun OnboardingHubScreen(
    onOpenLibrary: () -> Unit,
    onOpenManualSettings: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val typography = LocalAuraTypography.current
    val pairingUrl by viewModel.pairingUrl.collectAsState()
    val lanIp by viewModel.lanIp.collectAsState()
    val lanBaseUrl by viewModel.lanBaseUrl.collectAsState()
    val scanFocus = remember { FocusRequester() }
    var clockText by remember { mutableStateOf(formatCurrentTime()) }
    var permissionHint by remember { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            permissionHint = null
            viewModel.scanLocalAndUsb(onStarted = onOpenLibrary)
        } else {
            permissionHint = "需要媒体读取权限才能扫描本地与 U 盘音乐，请在系统弹窗中允许"
        }
    }

    val startLocalScanWithPermission = {
        val perm = requiredAudioReadPermission()
        val hasPerm = ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            permissionHint = null
            viewModel.scanLocalAndUsb(onStarted = onOpenLibrary)
        } else {
            permissionLauncher.launch(perm)
        }
    }

    LaunchedEffect(Unit) {
        runCatching { scanFocus.requestFocus() }
    }

    LaunchedEffect(Unit) {
        while (true) {
            clockText = formatCurrentTime()
            delay(30_000L)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.sourceAddedEvents.collect {
            viewModel.completeOnboardingToConnect(onOpenLibrary)
        }
    }

    AmbientBackground(palette = HubAmbientPalette) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = AuraDimens.SafeHorizontal, vertical = AuraDimens.SafeVertical),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 1. Top Status Bar: Brand (left) + LAN Wi-Fi IP & Clock (right)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.12f))
                            .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.92f),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "LunaGlass · 露娜唱片",
                        style = typography.listTitle.copy(
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.White.copy(alpha = 0.92f)
                        )
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Wifi,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.72f),
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (lanIp.isNotBlank()) "局域网 Wi-Fi: $lanIp" else "局域网检测中...",
                        style = typography.subtitle.copy(
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = 0.75f)
                        )
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                    Text(
                        text = clockText,
                        style = typography.subtitle.copy(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.White.copy(alpha = 0.85f)
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 2. Hero Heading
            Text(
                text = "开始你的私有音乐之旅",
                style = typography.titleLarge.copy(
                    fontSize = 25.sp,
                    lineHeight = 32.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = permissionHint ?: "当前暂无音乐资源，请选择以下方式连接曲库",
                style = typography.subtitle.copy(
                    fontSize = 13.sp,
                    color = if (permissionHint != null) Color(0xFFFF9B9B) else Color.White.copy(alpha = 0.65f)
                )
            )

            Spacer(modifier = Modifier.height(14.dp))

            // 3. Dual Frosted Glass Cards
            Row(
                modifier = Modifier
                    .fillMaxWidth(0.86f)
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Left Card: Phone QR Pairing + LAN Address Pill + 3 Steps
                GlassSurface(
                    style = GlassStyle.Drawer,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 24.dp, vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = "01 · PAIR & REMOTE",
                                style = typography.eyebrow,
                                color = AuraColors.HiResGold.copy(alpha = 0.82f)
                            )
                            Text(
                                text = "手机扫码添加与遥控",
                                style = typography.titleLarge.copy(
                                    fontSize = 17.sp,
                                    lineHeight = 24.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "使用手机微信或浏览器扫码，免遥控器输入",
                                style = typography.subtitle.copy(
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                    color = Color.White.copy(alpha = 0.65f)
                                )
                            )
                        }

                        BoxWithConstraints(
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            val qrSize = minOf(118.dp, maxHeight.coerceAtLeast(84.dp))
                            if (pairingUrl.isNotBlank()) {
                                QrCodeImage(content = pairingUrl, size = qrSize)
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(qrSize)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Color.White.copy(alpha = 0.08f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "启动配对服务...",
                                        style = typography.subtitle.copy(fontSize = 11.sp),
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }

                        // LAN Address Pill
                        GlassSurface(
                            style = GlassStyle.Pill,
                            shape = RoundedCornerShape(999.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Link,
                                    contentDescription = null,
                                    tint = AuraColors.HiResGold.copy(alpha = 0.88f),
                                    modifier = Modifier.size(13.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (lanBaseUrl.isNotBlank()) "局域网地址: $lanBaseUrl" else "局域网地址准备中...",
                                    style = typography.subtitle.copy(
                                        fontSize = 11.5.sp,
                                        color = Color.White.copy(alpha = 0.88f)
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        // 3 Numbered Steps
                        Column(
                            modifier = Modifier.fillMaxWidth(0.92f),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            NumberedStepRow(step = "1", text = "确保手机与电视连接同一 Wi-Fi")
                            NumberedStepRow(step = "2", text = "手机微信或浏览器扫描上方二维码")
                            NumberedStepRow(step = "3", text = "在手机端添加 SMB / WebDAV / Navidrome")
                        }
                    }
                }

                // Right Card: TV Quick Actions
                GlassSurface(
                    style = GlassStyle.Card,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 24.dp, vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = "02 · QUICK START",
                                style = typography.eyebrow,
                                color = AuraColors.HiResGold.copy(alpha = 0.82f)
                            )
                            Text(
                                text = "电视端快捷操作",
                                style = typography.titleLarge.copy(
                                    fontSize = 17.sp,
                                    lineHeight = 24.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "使用遥控器直接扫描或添加音源",
                                style = typography.subtitle.copy(
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                    color = Color.White.copy(alpha = 0.65f)
                                )
                            )
                        }

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            QuickActionRow(
                                icon = Icons.Rounded.Usb,
                                label = "扫描本地与 U 盘",
                                modifier = Modifier.focusRequester(scanFocus),
                                onClick = startLocalScanWithPermission
                            )
                            QuickActionRow(
                                icon = Icons.Rounded.CreateNewFolder,
                                label = "电视端手动添加音源",
                                onClick = { viewModel.completeOnboardingToConnect(onOpenManualSettings) }
                            )
                        }

                        Text(
                            text = "支持热插拔自动检测 · 插入 U 盘即可开始扫描",
                            style = typography.subtitle.copy(
                                fontSize = 11.sp,
                                color = Color.White.copy(alpha = 0.56f)
                            ),
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 4. Bottom D-Pad Legend
            Text(
                text = "按 遥控器【方向键】选择 · 按【OK 键】确认 · 手机扫码后可随时在后台遥控",
                style = typography.subtitle.copy(
                    fontSize = 11.5.sp,
                    color = Color.White.copy(alpha = 0.58f)
                )
            )
        }
    }
}

@Composable
private fun NumberedStepRow(step: String, text: String) {
    val typography = LocalAuraTypography.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(CircleShape)
                .background(AuraColors.HiResGoldBg)
                .border(1.dp, AuraColors.HiResGold.copy(alpha = 0.32f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = step,
                style = typography.subtitle.copy(
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AuraColors.HiResGold
                )
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = text,
            style = typography.subtitle.copy(
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = Color.White.copy(alpha = 0.78f)
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun QuickActionRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val typography = LocalAuraTypography.current
    var isFocused by remember { mutableStateOf(false) }

    val iconTint by animateColorAsState(
        targetValue = if (isFocused) AuraColors.HiResGold else AuraColors.TextPrimary.copy(alpha = 0.86f),
        label = "quickActionIcon"
    )
    val iconBg by animateColorAsState(
        targetValue = if (isFocused) AuraColors.HiResGoldBg else Color.White.copy(alpha = 0.08f),
        label = "quickActionIconBg"
    )

    GlassSurface(
        style = GlassStyle.Pill,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .height(54.dp)
            .onFocusChanged { isFocused = it.isFocused }
            .auraSpringFocus(
                glowColor = AuraColors.HiResGold,
                focusedScale = 1.035f,
                cornerRadius = 16.dp
            )
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(iconBg)
                    .border(
                        width = 1.dp,
                        color = if (isFocused) AuraColors.HiResGold.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.14f),
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = label,
                modifier = Modifier.weight(1f),
                style = typography.titleLarge.copy(
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                    fontWeight = if (isFocused) FontWeight.SemiBold else FontWeight.Medium,
                    color = AuraColors.TextPrimary
                )
            )
            Text(
                text = "›",
                style = typography.titleLarge,
                color = if (isFocused) AuraColors.HiResGold else AuraColors.TextSecondary.copy(alpha = 0.5f)
            )
        }
    }
}

private fun formatCurrentTime(): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
