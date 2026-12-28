package com.auramusic.tv.feature.settings

import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.media3.common.util.UnstableApi
import androidx.tv.material3.Text
import com.auramusic.tv.core.audio.model.AcousticPreset
import com.auramusic.tv.core.audio.model.SourceType
import com.auramusic.tv.core.data.db.SourceEntity
import com.auramusic.tv.core.data.update.UpdateUiState
import com.auramusic.tv.core.design.components.GlassStyle
import com.auramusic.tv.core.design.components.GlassSurface
import com.auramusic.tv.core.design.components.QrCodeImage
import com.auramusic.tv.core.design.components.auraSpringFocus
import com.auramusic.tv.core.design.theme.AuraColors
import com.auramusic.tv.core.design.theme.LocalAuraTypography

private sealed interface ConfirmDialogState {
    data class DeleteSource(val source: SourceEntity) : ConfirmDialogState
    data object ClearCache : ConfirmDialogState
}

private data class EditingFieldState(
    val title: String,
    val hint: String,
    val initialValue: String,
    val isPassword: Boolean = false,
    val onConfirm: (String) -> Unit
)

/**
 * Streamlined 3-category Settings screen tailored for Android TV D-pad ergonomics:
 * - 数据源与曲库 | 播放与显示 | 手机遥控与关于
 * - Deterministic D-pad topology: Left rail Right -> rightFirstFocus; Top capsule Down -> railFocusRequester
 * - Focusing a left-rail category immediately switches the right panel (no OK required)
 * - Click-to-edit rows prevent TV IME popups during D-pad traversal
 */
@UnstableApi
@Composable
fun SettingsScreen(
    accentColor: Color,
    railFocusRequester: FocusRequester = remember { FocusRequester() },
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val installedVersion = remember(context) {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }
    val typography = LocalAuraTypography.current
    val settings by viewModel.settings.collectAsState()
    val sources by viewModel.sources.collectAsState()
    val scanProgress by viewModel.scanProgress.collectAsState()
    val pairingUrl by viewModel.pairingUrl.collectAsState()
    val lanBaseUrl by viewModel.lanBaseUrl.collectAsState()
    val cacheSizeMb by viewModel.cacheSizeMb.collectAsState()
    val manualAddStatus by viewModel.manualAddStatus.collectAsState()
    val isTestingSource by viewModel.isTestingSource.collectAsState()
    val updateState by viewModel.updateState.collectAsState()

    var selectedCategory by remember { mutableStateOf(SettingsCategory.SOURCES) }
    var pendingDialog by remember { mutableStateOf<ConfirmDialogState?>(null) }
    var editingField by remember { mutableStateOf<EditingFieldState?>(null) }
    var showAddSourceForm by remember { mutableStateOf(false) }
    var permissionMessage by remember { mutableStateOf<String?>(null) }

    // Manual add form states
    var formType by remember { mutableStateOf(SourceType.SUBSONIC) }
    var formName by remember { mutableStateOf("") }
    var formHost by remember { mutableStateOf("") }
    var formShare by remember { mutableStateOf("") }
    var formUser by remember { mutableStateOf("") }
    var formPassword by remember { mutableStateOf("") }

    val rightFirstFocus = remember { FocusRequester() }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            permissionMessage = null
            viewModel.scanLocalAndUsb()
        } else {
            permissionMessage = "未获得媒体读取权限，请在系统权限弹窗中允许后再扫描本地与 U 盘"
        }
    }

    val triggerLocalScan = {
        val perm = requiredAudioReadPermission()
        val hasPerm = ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            permissionMessage = null
            viewModel.scanLocalAndUsb()
        } else {
            permissionLauncher.launch(perm)
        }
    }

    BackHandler(enabled = editingField != null || pendingDialog != null || showAddSourceForm) {
        when {
            editingField != null -> editingField = null
            pendingDialog != null -> pendingDialog = null
            else -> {
                showAddSourceForm = false
                viewModel.clearManualAddStatus()
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 64.dp)
                .focusProperties { canFocus = pendingDialog == null && editingField == null },
            horizontalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            // Left Category Rail (3 streamlined tabs)
            Column(
                modifier = Modifier.width(216.dp).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "PREFERENCES",
                    style = typography.eyebrow,
                    color = AuraColors.HiResGold.copy(alpha = 0.78f),
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                )
                SettingsCategory.entries.forEachIndexed { idx, cat ->
                    val selected = cat == selectedCategory
                    GlassSurface(
                        style = if (selected) GlassStyle.Pill else GlassStyle.Card,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (idx == 0) Modifier.focusRequester(railFocusRequester) else Modifier)
                            .focusProperties { right = rightFirstFocus }
                            .auraSpringFocus(
                                glowColor = if (selected) AuraColors.HiResGold else accentColor,
                                focusedScale = 1.03f,
                                cornerRadius = 16.dp,
                                onFocused = { selectedCategory = cat }
                            )
                            .clickable { selectedCategory = cat }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (selected) AuraColors.HiResGoldBg else Color.Transparent)
                                .padding(horizontal = 16.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(if (selected) 8.dp else 6.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (selected) AuraColors.HiResGold else Color.White.copy(alpha = 0.24f)
                                    )
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(1.dp)
                            ) {
                                Text(
                                    text = "0${idx + 1}",
                                    style = typography.microBadge,
                                    color = if (selected) AuraColors.HiResGold else AuraColors.TextSecondary.copy(alpha = 0.55f)
                                )
                                Text(
                                    text = cat.label,
                                    style = typography.listTitle,
                                    color = if (selected) AuraColors.TextPrimary else AuraColors.TextSecondary
                                )
                            }
                        }
                    }
                }
            }

            // Right Content Panel (always scrollable)
            GlassSurface(
                style = GlassStyle.Drawer,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.weight(1f).fillMaxHeight()
            ) {
                Box(modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 18.dp)) {
                    when (selectedCategory) {
                        SettingsCategory.SOURCES -> {
                            LazyColumn(
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                contentPadding = PaddingValues(vertical = 6.dp, horizontal = 4.dp)
                            ) {
                                item {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            text = "SOURCE LIBRARY",
                                            style = typography.eyebrow,
                                            color = AuraColors.HiResGold.copy(alpha = 0.78f)
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text("已接入音源 (${sources.size})", style = typography.titleLarge)
                                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                SettingsActionButton(
                                                    label = if (showAddSourceForm) "收起表单" else "+ 手动添加音源",
                                                    glowColor = accentColor,
                                                    modifier = Modifier.focusRequester(rightFirstFocus)
                                                ) {
                                                    showAddSourceForm = !showAddSourceForm
                                                    viewModel.clearManualAddStatus()
                                                }
                                                SettingsActionButton("扫描本地 / U 盘", accentColor, onClick = triggerLocalScan)
                                            }
                                        }
                                    }
                                }

                                if (permissionMessage != null) {
                                    item {
                                        Text(
                                            text = permissionMessage.orEmpty(),
                                            style = typography.microBadge,
                                            color = AuraColors.DangerAccent
                                        )
                                    }
                                }

                                if (showAddSourceForm) {
                                    item {
                                        GlassSurface(
                                            style = GlassStyle.Card,
                                            shape = RoundedCornerShape(16.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(16.dp),
                                                verticalArrangement = Arrangement.spacedBy(10.dp)
                                            ) {
                                                Text(
                                                    text = "按【方向键】选择字段，按【OK 键】再弹出输入法，避免误弹键盘",
                                                    style = typography.microBadge
                                                )

                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                listOf(
                                                    SourceType.SUBSONIC to "Navidrome",
                                                    SourceType.WEBDAV to "WebDAV",
                                                    SourceType.SMB to "SMB / NAS"
                                                ).forEach { (type, label) ->
                                                    val active = formType == type
                                                    GlassSurface(
                                                        style = if (active) GlassStyle.Pill else GlassStyle.Card,
                                                        shape = RoundedCornerShape(999.dp),
                                                        modifier = Modifier
                                                            .auraSpringFocus(
                                                                glowColor = if (active) AuraColors.HiResGold else accentColor,
                                                                focusedScale = 1.04f,
                                                                cornerRadius = 999.dp
                                                            )
                                                            .clickable { formType = type }
                                                    ) {
                                                        Row(
                                                            modifier = Modifier
                                                                .background(if (active) AuraColors.HiResGoldBg else Color.Transparent)
                                                                .padding(horizontal = 14.dp, vertical = 8.dp)
                                                        ) {
                                                            Text(
                                                                label,
                                                                style = typography.microBadge,
                                                                color = if (active) AuraColors.HiResGold else AuraColors.TextPrimary
                                                            )
                                                        }
                                                    }
                                                }
                                            }

                                            TvFieldButtonRow(
                                                label = "服务器地址",
                                                value = formHost,
                                                placeholder = when (formType) {
                                                    SourceType.SUBSONIC -> "按 OK 输入，如 192.168.5.145:14533（无需 http://）"
                                                    SourceType.WEBDAV -> "按 OK 输入，如 192.168.5.10:5005/music"
                                                    else -> "按 OK 输入，如 192.168.5.10/music"
                                                },
                                                accentColor = accentColor
                                            ) {
                                                editingField = EditingFieldState(
                                                    title = "输入服务器地址（无需 http://）",
                                                    hint = "例如 192.168.5.145:14533",
                                                    initialValue = formHost,
                                                    onConfirm = { formHost = it.trim() }
                                                )
                                            }

                                            if (formType == SourceType.SMB) {
                                                TvFieldButtonRow(
                                                    label = "共享目录",
                                                    value = formShare,
                                                    placeholder = "可选，如 music（地址已含目录可留空）",
                                                    accentColor = accentColor
                                                ) {
                                                    editingField = EditingFieldState(
                                                        title = "输入 SMB 共享目录名",
                                                        hint = "例如 music",
                                                        initialValue = formShare,
                                                        onConfirm = { formShare = it.trim() }
                                                    )
                                                }
                                            }

                                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                Box(modifier = Modifier.weight(1f)) {
                                                    TvFieldButtonRow(
                                                        label = "用户名",
                                                        value = formUser,
                                                        placeholder = "可留空（匿名）",
                                                        accentColor = accentColor
                                                    ) {
                                                        editingField = EditingFieldState(
                                                            title = "输入用户名",
                                                            hint = "可留空",
                                                            initialValue = formUser,
                                                            onConfirm = { formUser = it.trim() }
                                                        )
                                                    }
                                                }
                                                Box(modifier = Modifier.weight(1f)) {
                                                    TvFieldButtonRow(
                                                        label = "密码",
                                                        value = if (formPassword.isNotEmpty()) "•".repeat(formPassword.length) else "",
                                                        placeholder = "按 OK 输入密码",
                                                        accentColor = accentColor
                                                    ) {
                                                        editingField = EditingFieldState(
                                                            title = "输入密码",
                                                            hint = "输入登录密码",
                                                            initialValue = formPassword,
                                                            isPassword = true,
                                                            onConfirm = { formPassword = it }
                                                        )
                                                    }
                                                }
                                            }

                                            TvFieldButtonRow(
                                                label = "音源备注名",
                                                value = formName,
                                                placeholder = "可选，如 客厅 Navidrome",
                                                accentColor = accentColor
                                            ) {
                                                editingField = EditingFieldState(
                                                    title = "输入音源备注名",
                                                    hint = "例如 客厅 Navidrome",
                                                    initialValue = formName,
                                                    onConfirm = { formName = it.trim() }
                                                )
                                            }

                                            if (!manualAddStatus.isNullOrBlank()) {
                                                Text(
                                                    text = manualAddStatus.orEmpty(),
                                                    style = typography.microBadge,
                                                    color = if (manualAddStatus!!.contains("失败")) AuraColors.DangerAccent else AuraColors.TextPrimary
                                                )
                                            }

                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = if (lanBaseUrl.isNotBlank()) "嫌遥控器打字慢？手机打开 $lanBaseUrl 更快捷" else "也可扫码配置",
                                                    style = typography.microBadge
                                                )
                                                SettingsActionButton(
                                                    label = if (isTestingSource) "正在校验..." else "校验并保存扫描",
                                                    glowColor = accentColor
                                                ) {
                                                    if (!isTestingSource) {
                                                        viewModel.addManualSource(
                                                            type = formType,
                                                            name = formName,
                                                            host = formHost,
                                                            shareOrRootPath = formShare,
                                                            username = formUser,
                                                            password = formPassword
                                                        ) {
                                                            showAddSourceForm = false
                                                            formHost = ""
                                                            formPassword = ""
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        }
                                    }
                                }

                                if (scanProgress.isScanning) {
                                    item {
                                        Text(
                                            text = "正在扫描 ${scanProgress.sourceName}：已发现 ${scanProgress.scannedCount} 首 · ${scanProgress.currentItem}",
                                            style = typography.subtitle,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                } else if (!scanProgress.lastError.isNullOrBlank()) {
                                    item {
                                        Text(
                                            text = "上次扫描提示：${scanProgress.lastError}",
                                            style = typography.microBadge,
                                            color = AuraColors.DangerAccent
                                        )
                                    }
                                }

                                if (sources.isEmpty() && !showAddSourceForm) {
                                    item {
                                        GlassSurface(
                                            style = GlassStyle.Card,
                                            shape = RoundedCornerShape(16.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(16.dp),
                                                horizontalArrangement = Arrangement.spacedBy(18.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                if (pairingUrl.isNotBlank()) {
                                                    QrCodeImage(content = pairingUrl, size = 104.dp)
                                                }
                                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    Text("还没有外部音源，两种方式快速接入：", style = typography.listTitle)
                                                    Text("1. 微信 / 手机浏览器扫左侧二维码，直接粘贴 Navidrome / WebDAV / SMB 地址（免填 http://）", style = typography.microBadge)
                                                    Text("2. 或点上方【+ 手动添加音源】或【扫描本地 / U 盘】", style = typography.microBadge)
                                                }
                                            }
                                        }
                                    }
                                }

                                items(sources, key = { it.id }) { src ->
                                    GlassSurface(
                                        style = GlassStyle.Card,
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(14.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Text(
                                                    "${src.name} (${if (src.isOnline) "在线" else "离线软隐藏"})",
                                                    style = typography.listTitle,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    "${src.type} · ${src.trackCount} 首 · ${src.host}",
                                                    style = typography.microBadge,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                SettingsActionButton("刷新", accentColor) { viewModel.rescanSource(src) }
                                                SettingsActionButton("删除", AuraColors.DangerAccent) {
                                                    pendingDialog = ConfirmDialogState.DeleteSource(src)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        SettingsCategory.PLAYBACK_DISPLAY -> {
                            val presetRows = AcousticPreset.entries.chunked(3)
                            LazyColumn(
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                contentPadding = PaddingValues(vertical = 6.dp, horizontal = 4.dp)
                            ) {
                                item {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            text = "ACOUSTIC PROFILES",
                                            style = typography.eyebrow,
                                            color = AuraColors.HiResGold.copy(alpha = 0.78f)
                                        )
                                        Text("声学场景预设（焦点移入即试听，按 OK 锁定）", style = typography.titleLarge)
                                    }
                                }
                                itemsIndexed(presetRows) { rowIdx, rowPresets ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        rowPresets.forEachIndexed { colIdx, preset ->
                                            val locked = settings.acousticPreset == preset
                                            GlassSurface(
                                                style = GlassStyle.Card,
                                                shape = RoundedCornerShape(16.dp),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .then(
                                                        if (rowIdx == 0 && colIdx == 0) {
                                                            Modifier.focusRequester(rightFirstFocus)
                                                        } else {
                                                            Modifier
                                                        }
                                                    )
                                                    .auraSpringFocus(
                                                        glowColor = if (locked) AuraColors.HiResGold else accentColor,
                                                        focusedScale = 1.04f,
                                                        cornerRadius = 16.dp,
                                                        onFocused = { viewModel.previewAcousticPreset(preset) }
                                                    )
                                                    .clickable { viewModel.lockAcousticPreset(preset) }
                                            ) {
                                                Column(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .background(if (locked) AuraColors.HiResGoldBg else Color.Transparent)
                                                        .padding(12.dp),
                                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                    ) {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(6.dp)
                                                                .clip(CircleShape)
                                                                .background(
                                                                    if (locked) AuraColors.HiResGold
                                                                    else Color.White.copy(alpha = 0.28f)
                                                                )
                                                        )
                                                        Text(
                                                            text = if (locked) "${preset.title} ✓" else preset.title,
                                                            style = typography.listTitle,
                                                            color = if (locked) AuraColors.HiResGold else AuraColors.TextPrimary
                                                        )
                                                    }
                                                    Text(preset.subtitle, style = typography.microBadge)
                                                }
                                            }
                                        }
                                    }
                                }
                                item {
                                    SettingsToggleRow(
                                        title = "响度均衡 ReplayGain",
                                        subtitle = "平滑不同专辑之间的音量落差",
                                        checked = settings.replayGainEnabled,
                                        accentColor = accentColor,
                                        valueOverride = settings.replayGainMode.label,
                                        onToggle = viewModel::cycleReplayGain
                                    )
                                }
                                item {
                                    SettingsToggleRow(
                                        title = "无缝播放 Gapless",
                                        subtitle = "消除现场专辑与概念专辑曲目间的停顿",
                                        checked = settings.gaplessEnabled,
                                        accentColor = accentColor,
                                        onToggle = viewModel::toggleGapless
                                    )
                                }
                                item {
                                    SettingsToggleRow(
                                        title = "自动沉浸倒计时",
                                        subtitle = "播放页无操作 ${settings.immersiveTimeoutSec} 秒后自动隐藏控制栏",
                                        checked = true,
                                        accentColor = accentColor,
                                        valueOverride = "${settings.immersiveTimeoutSec}s",
                                        onToggle = viewModel::cycleImmersiveTimeout
                                    )
                                }
                                item {
                                    SettingsToggleRow(
                                        title = "音频低频律动光晕",
                                        subtitle = "采样 60–250Hz 低频能量驱动唱片背后单层呼吸光晕",
                                        checked = settings.beatGlowEnabled,
                                        accentColor = accentColor,
                                        onToggle = viewModel::toggleBeatGlow
                                    )
                                }
                                item {
                                    SettingsToggleRow(
                                        title = "性能模式（低配电视降级）",
                                        subtitle = "关闭音频律动光晕并启用不透明深底，低配芯片也能稳保 60fps",
                                        checked = settings.performanceMode,
                                        accentColor = accentColor,
                                        onToggle = viewModel::togglePerformanceMode
                                    )
                                }
                            }
                        }

                        SettingsCategory.REMOTE_ABOUT -> {
                            LazyColumn(
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                                contentPadding = PaddingValues(vertical = 6.dp, horizontal = 4.dp)
                            ) {
                                item {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(
                                                text = "DEVICE & REMOTE",
                                                style = typography.eyebrow,
                                                color = AuraColors.HiResGold.copy(alpha = 0.78f)
                                            )
                                            Text("手机遥控与关于", style = typography.titleLarge)
                                        }
                                        VersionStatusBadge(installedVersion)
                                    }
                                }
                                item {
                                    GlassSurface(
                                        style = GlassStyle.Card,
                                        shape = RoundedCornerShape(16.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(18.dp),
                                            horizontalArrangement = Arrangement.spacedBy(22.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            if (pairingUrl.isNotBlank()) {
                                                QrCodeImage(content = pairingUrl, size = 136.dp)
                                            }
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Text("手机扫码 Web / PWA 遥控器", style = typography.titleLarge)
                                                Text("局域网地址：${lanBaseUrl.ifBlank { "启动中..." }}", style = typography.subtitle)
                                                Text("手机浏览器可“添加到主屏幕”，随时选歌、切歌、添音源。", style = typography.microBadge)
                                                Spacer(modifier = Modifier.height(2.dp))
                                                SettingsActionButton(
                                                    label = "重置配对码（吊销旧手机连接）",
                                                    glowColor = AuraColors.DangerAccent,
                                                    modifier = Modifier.focusRequester(rightFirstFocus)
                                                ) {
                                                    viewModel.resetPairingCode()
                                                }
                                            }
                                        }
                                    }
                                }

                                item {
                                    GlassSurface(
                                        style = GlassStyle.Card,
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Text("4K 封面缓存", style = typography.listTitle)
                                                Text(
                                                    "当前已用 ${String.format(java.util.Locale.getDefault(), "%.1f", cacheSizeMb)} MB（自动上限 500 MB，超出自动清理旧封面）",
                                                    style = typography.microBadge
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(12.dp))
                                            SettingsActionButton("清理缓存", AuraColors.DangerAccent) {
                                                pendingDialog = ConfirmDialogState.ClearCache
                                            }
                                        }
                                    }
                                }

                                item {
                                    SettingsToggleRow(
                                        title = "匿名使用统计（不含曲目与隐私）",
                                        subtitle = "用随机安装标识统计激活、启动、日活、留存、页面访问与兼容性，不含曲目或服务器地址",
                                        checked = settings.telemetryEnabled,
                                        accentColor = accentColor,
                                        onToggle = viewModel::toggleTelemetry
                                    )
                                }

                                item {
                                    val updateSubtitle = when (val st = updateState) {
                                        UpdateUiState.Idle -> if (settings.customUpdateManifestUrl.isNotBlank()) {
                                            "已配置自定义更新源，点击立即检查新版本"
                                        } else {
                                            "支持多源自动兜底与 SHA-256 校验"
                                        }
                                        UpdateUiState.Checking -> "正在检查新版本..."
                                        UpdateUiState.NotConfigured -> "尚未配置更新清单地址，可点右侧填入测试源 URL"
                                        is UpdateUiState.UpToDate -> "当前已是最新版本（v${st.currentVersionName}）"
                                        is UpdateUiState.Available -> if (st.isForced) {
                                            "需更新至 v${st.manifest.versionName} 才能继续使用"
                                        } else {
                                            "发现新版本 v${st.manifest.versionName}：${st.manifest.resolvedChangelog().firstOrNull() ?: "性能优化与问题修复"}"
                                        }
                                        is UpdateUiState.Downloading -> "正在下载 v${st.manifest.versionName}：${st.progressPercent}%"
                                        is UpdateUiState.ReadyToInstall -> "v${st.manifest.versionName} 校验通过，点击拉起系统安装"
                                        is UpdateUiState.Error -> st.message
                                    }
                                    val primaryUpdateLabel = when (updateState) {
                                        UpdateUiState.Checking -> "检查中..."
                                        is UpdateUiState.Available -> "立即更新"
                                        is UpdateUiState.Downloading -> "下载中..."
                                        is UpdateUiState.ReadyToInstall -> "立即安装"
                                        else -> "检查更新"
                                    }
                                    GlassSurface(
                                        style = GlassStyle.Card,
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Text("应用更新（露娜唱片 · LunaGlass v$installedVersion）", style = typography.listTitle)
                                            Text(
                                                text = updateSubtitle,
                                                style = typography.microBadge,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            SettingsActionButton(primaryUpdateLabel, accentColor) {
                                                when (val st = updateState) {
                                                    is UpdateUiState.Available -> viewModel.downloadAndInstallUpdate(st.manifest)
                                                    is UpdateUiState.ReadyToInstall -> viewModel.installReadyApk(st.apkFile)
                                                    UpdateUiState.Checking, is UpdateUiState.Downloading -> Unit
                                                    else -> viewModel.checkForUpdate()
                                                }
                                            }
                                            SettingsActionButton("更新源", Color.White) {
                                                editingField = EditingFieldState(
                                                    title = "自定义更新清单 URL（version.json）",
                                                    hint = "例如 https://your-domain/version.json（留空恢复默认）",
                                                    initialValue = settings.customUpdateManifestUrl,
                                                    onConfirm = { viewModel.setCustomUpdateManifestUrl(it) }
                                                )
                                            }
                                        }
                                        }
                                    }
                                }

                                item {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            VersionStatusBadge(installedVersion)
                                            Text("当前已安装正式版", style = typography.microBadge)
                                        }
                                        Text(
                                            "开源技术栈：Jetpack Compose for TV · Media3 · Room · Coil 3 · SMBJ · Ktor",
                                            style = typography.microBadge
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Single-field TV text input dialog (opens ONLY when user explicitly clicks OK on a field)
        editingField?.let { field ->
            TvTextEditDialog(
                field = field,
                accentColor = accentColor,
                onDismiss = { editingField = null }
            )
        }

        // Full-screen anti-misclick confirmation overlay
        pendingDialog?.let { dialog ->
            SafeConfirmDialog(
                title = when (dialog) {
                    is ConfirmDialogState.DeleteSource -> "确认删除音源《${dialog.source.name}》？"
                    ConfirmDialogState.ClearCache -> "确认清理全部 4K 封面缓存？"
                },
                message = when (dialog) {
                    is ConfirmDialogState.DeleteSource -> "将同时移除该音源在本地的曲目索引（不会删除 NAS 或 U 盘原文件）。"
                    ConfirmDialogState.ClearCache -> "清理后下次浏览专辑时将重新生成 WebP 缩略图。"
                },
                onCancel = { pendingDialog = null },
                onConfirm = {
                    when (dialog) {
                        is ConfirmDialogState.DeleteSource -> viewModel.deleteSource(dialog.source.id)
                        ConfirmDialogState.ClearCache -> viewModel.clearCoverCache()
                    }
                    pendingDialog = null
                }
            )
        }
    }
}

@Composable
private fun TvFieldButtonRow(
    label: String,
    value: String,
    placeholder: String,
    accentColor: Color,
    onClick: () -> Unit
) {
    val typography = LocalAuraTypography.current
    GlassSurface(
        style = GlassStyle.Card,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .auraSpringFocus(accentColor, focusedScale = 1.02f, cornerRadius = 14.dp)
            .clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(label, style = typography.microBadge, color = AuraColors.TextSecondary)
            Text(
                text = value.ifBlank { placeholder },
                style = typography.listTitle,
                color = if (value.isNotBlank()) AuraColors.TextPrimary else AuraColors.TextSecondary.copy(alpha = 0.55f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TvTextEditDialog(
    field: EditingFieldState,
    accentColor: Color,
    onDismiss: () -> Unit
) {
    val typography = LocalAuraTypography.current
    var text by remember(field) { mutableStateOf(field.initialValue) }
    val inputFocus = remember { FocusRequester() }

    LaunchedEffect(field) {
        runCatching { inputFocus.requestFocus() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.74f)),
        contentAlignment = Alignment.Center
    ) {
        GlassSurface(
            style = GlassStyle.Drawer,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.width(480.dp)
        ) {
            Column(
                modifier = Modifier.padding(26.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(field.title, style = typography.titleLarge)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White.copy(alpha = 0.12f))
                        .border(1.5.dp, Color.White.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    if (text.isEmpty()) {
                        Text(field.hint, style = typography.subtitle, color = AuraColors.TextSecondary.copy(alpha = 0.55f))
                    }
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        singleLine = true,
                        textStyle = typography.listTitle.copy(color = AuraColors.TextPrimary),
                        cursorBrush = SolidColor(Color.White),
                        visualTransformation = if (field.isPassword) PasswordVisualTransformation() else VisualTransformation.None,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = {
                            field.onConfirm(text)
                            onDismiss()
                        }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(inputFocus)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End)
                ) {
                    SettingsActionButton("取消", Color.White, onClick = onDismiss)
                    SettingsActionButton("确定", accentColor) {
                        field.onConfirm(text)
                        onDismiss()
                    }
                }
            }
        }
    }
}

@Composable
private fun SafeConfirmDialog(
    title: String,
    message: String,
    onCancel: () -> Unit,
    onConfirm: () -> Unit
) {
    val typography = LocalAuraTypography.current
    val cancelFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { cancelFocus.requestFocus() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.68f)),
        contentAlignment = Alignment.Center
    ) {
        GlassSurface(
            style = GlassStyle.Drawer,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.width(440.dp)
        ) {
            Column(
                modifier = Modifier.padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(title, style = typography.titleLarge)
                Text(message, style = typography.subtitle)
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.End)
                ) {
                    Box(
                        modifier = Modifier
                            .focusRequester(cancelFocus)
                            .auraSpringFocus(AuraColors.DefaultAmbientAccent, focusedScale = 1.06f, cornerRadius = 12.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.18f))
                            .clickable(onClick = onCancel)
                            .padding(horizontal = 24.dp, vertical = 10.dp)
                    ) {
                        Text("取消", style = typography.listTitle)
                    }

                    Box(
                        modifier = Modifier
                            .auraSpringFocus(AuraColors.DangerAccent, focusedScale = 1.06f, cornerRadius = 12.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(AuraColors.DangerAccent.copy(alpha = 0.32f))
                            .clickable(onClick = onConfirm)
                            .padding(horizontal = 24.dp, vertical = 10.dp)
                    ) {
                        Text("确认执行", style = typography.listTitle)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    accentColor: Color,
    onToggle: () -> Unit,
    valueOverride: String? = null,
    modifier: Modifier = Modifier
) {
    val typography = LocalAuraTypography.current
    GlassSurface(
        style = GlassStyle.Card,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .auraSpringFocus(accentColor, focusedScale = 1.02f, cornerRadius = 16.dp)
            .clickable(onClick = onToggle)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(title, style = typography.listTitle)
                Text(subtitle, style = typography.microBadge)
            }
            Spacer(modifier = Modifier.width(14.dp))
            GlassSurface(
                style = GlassStyle.Pill,
                shape = RoundedCornerShape(999.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(if (checked) AuraColors.HiResGold else Color.White.copy(alpha = 0.28f))
                    )
                    Text(
                        text = valueOverride ?: if (checked) "已开启" else "已关闭",
                        style = typography.microBadge,
                        color = if (checked) AuraColors.HiResGold else AuraColors.TextSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsActionButton(
    label: String,
    glowColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val typography = LocalAuraTypography.current
    GlassSurface(
        style = GlassStyle.Pill,
        shape = RoundedCornerShape(999.dp),
        modifier = modifier
            .auraSpringFocus(glowColor, focusedScale = 1.05f, cornerRadius = 999.dp)
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .background(glowColor.copy(alpha = 0.20f))
                .padding(horizontal = 16.dp, vertical = 9.dp)
        ) {
            Text(label, style = typography.microBadge, color = AuraColors.TextPrimary)
        }
    }
}

@Composable
private fun VersionStatusBadge(versionName: String) {
    val typography = LocalAuraTypography.current
    GlassSurface(
        style = GlassStyle.Pill,
        shape = RoundedCornerShape(999.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(AuraColors.HiResGold)
            )
            Text(
                text = "LunaGlass v$versionName",
                style = typography.microBadge,
                color = AuraColors.HiResGold
            )
        }
    }
}
