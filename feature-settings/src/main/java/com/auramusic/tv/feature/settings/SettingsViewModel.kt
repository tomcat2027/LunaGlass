package com.auramusic.tv.feature.settings

import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.auramusic.tv.core.audio.engine.AuraPlaybackEngine
import com.auramusic.tv.core.audio.model.AcousticPreset
import com.auramusic.tv.core.audio.model.SourceType
import com.auramusic.tv.core.data.cache.CoverCacheManager
import com.auramusic.tv.core.data.db.SourceEntity
import com.auramusic.tv.core.data.prefs.AppPreferences
import com.auramusic.tv.core.data.prefs.UserSettings
import com.auramusic.tv.core.data.repository.MusicRepository
import com.auramusic.tv.core.data.scanner.ScanProgress
import com.auramusic.tv.core.data.telemetry.TelemetryTracker
import com.auramusic.tv.core.data.update.AppUpdateManager
import com.auramusic.tv.core.data.update.UpdateManifest
import com.auramusic.tv.core.data.update.UpdateUiState
import com.auramusic.tv.core.webserver.AuraWebServer
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

enum class SettingsCategory(val label: String) {
    SOURCES("数据源与曲库"),
    PLAYBACK_DISPLAY("播放与显示"),
    REMOTE_ABOUT("手机遥控与关于")
}

@UnstableApi
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repository: MusicRepository,
    private val playbackEngine: AuraPlaybackEngine,
    private val preferences: AppPreferences,
    private val coverCacheManager: CoverCacheManager,
    private val webServer: AuraWebServer,
    private val updateManager: AppUpdateManager,
    private val telemetry: TelemetryTracker
) : ViewModel() {

    /** Test seam: local JVM tests replace scope with an injected scope. */
    internal var testScope: CoroutineScope? = null
    private val scope: CoroutineScope get() = testScope ?: viewModelScope

    val settings: StateFlow<UserSettings> = preferences.settingsFlow
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), UserSettings())

    val sources: StateFlow<List<SourceEntity>> = repository.sourcesFlow
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val scanProgress: StateFlow<ScanProgress> = repository.syncManager.scanProgress
    val pairingUrl: StateFlow<String> = webServer.pairingUrl
    val lanIp: StateFlow<String> = webServer.lanIp
    val lanBaseUrl: StateFlow<String> = webServer.lanBaseUrl
    val sourceAddedEvents = repository.sourceAddedEvents
    val updateState: StateFlow<UpdateUiState> = updateManager.state

    private val _cacheSizeMb = MutableStateFlow(0f)
    val cacheSizeMb: StateFlow<Float> = _cacheSizeMb.asStateFlow()

    private val _manualAddStatus = MutableStateFlow<String?>(null)
    val manualAddStatus: StateFlow<String?> = _manualAddStatus.asStateFlow()

    private val _isTestingSource = MutableStateFlow(false)
    val isTestingSource: StateFlow<Boolean> = _isTestingSource.asStateFlow()

    init {
        refreshCacheSize()
    }

    fun clearManualAddStatus() {
        _manualAddStatus.value = null
    }

    fun addManualSource(
        type: SourceType,
        name: String,
        host: String,
        shareOrRootPath: String,
        username: String,
        password: String,
        onSuccess: () -> Unit
    ) {
        if (_isTestingSource.value) return
        if (host.isBlank()) {
            _manualAddStatus.value = "请先填写服务器地址（如 192.168.5.145:14533）"
            return
        }
        scope.launch {
            _isTestingSource.value = true
            _manualAddStatus.value = "正在校验连接..."
            val entity = SourceEntity(
                id = "",
                name = name.ifBlank { "${type.name} 曲库" },
                type = type.name,
                host = host.trim(),
                shareOrRootPath = shareOrRootPath.trim(),
                username = username.trim(),
                password = password
            )
            try {
                repository.syncManager.testConnection(entity).getOrThrow()
                repository.addAndScanSource(entity)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                telemetry.track("source_add_result", mapOf("sourceType" to type.name, "success" to "false"))
                _manualAddStatus.value = "连接失败：${e.message ?: "请检查地址与账号"}"
                return@launch
            } finally {
                _isTestingSource.value = false
            }
            telemetry.track("source_add_result", mapOf("sourceType" to type.name, "success" to "true"))
            _manualAddStatus.value = "连接成功，已开始扫描曲库"
            onSuccess()
        }
    }

    fun refreshCacheSize() {
        scope.launch {
            val bytes = coverCacheManager.getCacheSizeBytes()
            _cacheSizeMb.value = bytes / (1024f * 1024f)
        }
    }

    fun completeOnboardingToConnect(onOpenEmptyHub: () -> Unit) {
        scope.launch {
            preferences.setOnboardingCompleted(true)
            onOpenEmptyHub()
        }
    }

    fun scanLocalAndUsb(onStarted: () -> Unit = {}) {
        scope.launch {
            preferences.setOnboardingCompleted(true)
            val localSource = SourceEntity(
                id = "local_music_default",
                name = "本机与外接 U 盘",
                type = SourceType.LOCAL.name,
                host = com.auramusic.tv.core.data.scanner.LocalScanner.AUTO_LOCAL_AND_USB
            )
            repository.addAndScanSource(localSource)
            onStarted()
        }
    }

    fun rescanSource(source: SourceEntity) {
        repository.syncManager.triggerScan(source)
    }

    fun deleteSource(sourceId: String) {
        scope.launch {
            repository.deleteSource(sourceId)
        }
    }

    fun previewAcousticPreset(preset: AcousticPreset) {
        playbackEngine.setAcousticPreset(preset)
    }

    fun lockAcousticPreset(preset: AcousticPreset) {
        playbackEngine.setAcousticPreset(preset)
        scope.launch { preferences.setAcousticPreset(preset) }
    }

    fun cycleReplayGain() {
        val mode = settings.value.replayGainMode.next()
        playbackEngine.setReplayGainMode(mode)
        scope.launch { preferences.setReplayGainMode(mode) }
    }

    fun toggleReplayGain() {
        val next = !settings.value.replayGainEnabled
        playbackEngine.setReplayGainEnabled(next)
        scope.launch { preferences.setReplayGainEnabled(next) }
    }


    fun toggleGapless() {
        val next = !settings.value.gaplessEnabled
        playbackEngine.setGaplessEnabled(next)
        scope.launch { preferences.setGaplessEnabled(next) }
    }

    fun togglePerformanceMode() {
        val next = !settings.value.performanceMode
        playbackEngine.setBeatGlowEnabled(!next && settings.value.beatGlowEnabled)
        scope.launch { preferences.setPerformanceMode(next) }
    }

    fun toggleBeatGlow() {
        val next = !settings.value.beatGlowEnabled
        playbackEngine.setBeatGlowEnabled(next && !settings.value.performanceMode)
        scope.launch { preferences.setBeatGlowEnabled(next) }
    }

    fun cycleImmersiveTimeout() {
        val next = nextImmersiveTimeoutSec(settings.value.immersiveTimeoutSec)
        scope.launch { preferences.setImmersiveTimeoutSec(next) }
    }


    fun clearCoverCache() {
        scope.launch {
            coverCacheManager.clearAllCache()
            refreshCacheSize()
        }
    }

    fun resetPairingCode() {
        scope.launch {
            webServer.resetPairingToken()
        }
    }

    fun checkForUpdate() {
        scope.launch {
            updateManager.checkForUpdate(silent = false)
        }
    }

    fun downloadAndInstallUpdate(manifest: UpdateManifest) {
        scope.launch {
            updateManager.downloadAndInstall(manifest)
        }
    }

    fun installReadyApk(apkFile: File) {
        updateManager.launchSystemInstaller(apkFile)
    }

    fun dismissUpdatePrompt() {
        updateManager.dismissPrompt()
    }

    fun toggleTelemetry() {
        val next = !settings.value.telemetryEnabled
        scope.launch {
            telemetry.setEnabled(next)
        }
    }

    fun setCustomUpdateManifestUrl(url: String) {
        scope.launch {
            preferences.setCustomUpdateManifestUrl(url)
        }
    }
}

/** 12s → 15s → 30s → 12s; any unexpected value falls back to 12s. */
internal fun nextImmersiveTimeoutSec(current: Int): Int = when (current) {
    12 -> 15
    15 -> 30
    else -> 12
}
