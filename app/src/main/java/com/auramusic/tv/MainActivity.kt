package com.auramusic.tv

import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import com.auramusic.tv.core.audio.engine.AuraPlaybackEngine
import com.auramusic.tv.core.audio.model.SourceType
import com.auramusic.tv.core.data.db.SourceEntity
import com.auramusic.tv.core.data.prefs.AppPreferences
import com.auramusic.tv.core.data.prefs.UserSettings
import com.auramusic.tv.core.data.repository.MusicRepository
import com.auramusic.tv.core.data.scanner.UsbMountReceiver
import com.auramusic.tv.core.data.telemetry.TelemetryTracker
import com.auramusic.tv.core.data.update.AppUpdateManager
import com.auramusic.tv.core.data.update.UpdateUiState
import com.auramusic.tv.core.design.components.AmbientBackground
import com.auramusic.tv.core.design.components.GlassStyle
import com.auramusic.tv.core.design.components.GlassSurface
import com.auramusic.tv.core.design.theme.AuraDimens
import com.auramusic.tv.core.design.theme.AuraMusicTheme
import com.auramusic.tv.core.design.theme.LocalAuraTypography
import com.auramusic.tv.core.webserver.AuraWebServer
import com.auramusic.tv.feature.library.LibraryHomeScreen
import com.auramusic.tv.feature.library.LibraryViewModel
import com.auramusic.tv.feature.library.RecentAndPlaylistsScreen
import com.auramusic.tv.feature.library.SearchScreen
import com.auramusic.tv.feature.library.TopFloatingCapsule
import com.auramusic.tv.feature.library.TopNavTab
import com.auramusic.tv.feature.player.NowPlayingScreen
import com.auramusic.tv.feature.settings.OnboardingHubScreen
import com.auramusic.tv.feature.settings.SettingsScreen
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.inject.Inject

private enum class AppRoute {
    ONBOARDING_HUB,
    MAIN_SHELL,
    NOW_PLAYING
}

@UnstableApi
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var webServer: AuraWebServer
    @Inject lateinit var playbackEngine: AuraPlaybackEngine
    @Inject lateinit var repository: MusicRepository
    @Inject lateinit var preferences: AppPreferences
    @Inject lateinit var telemetry: TelemetryTracker
    @Inject lateinit var updateManager: AppUpdateManager

    // Retained over configuration changes, reset when the process or activity is replaced.
    class LaunchState : ViewModel() {
        var recorded = false
    }
    private val launchState by viewModels<LaunchState>()

    private var usbReceiver: UsbMountReceiver? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Start embedded Ktor CIO web/WebSocket server for phone PWA remote
        webServer.start()
        registerUsbHotPlugReceiver()
        restoreLastPlaybackSession()

        val coldStartMs = (SystemClock.elapsedRealtime() - AuraMusicApp.processStartElapsedMs).coerceAtLeast(0L)
        val dm = resources.displayMetrics
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                preferences.settingsFlow.first { it.hasCompletedOnboarding && it.telemetryEnabled }
                if (!launchState.recorded) {
                    launchState.recorded = true
                    telemetry.trackAppLaunch(coldStartMs, dm.widthPixels, dm.heightPixels)
                } else {
                    telemetry.track("app_active")
                }
                // A player left on screen overnight has no new Activity or page view.
                val zone = ZoneId.of("Asia/Shanghai")
                while (true) {
                    val now = ZonedDateTime.now(zone)
                    val tomorrow = now.toLocalDate().plusDays(1).atStartOfDay(zone)
                    delay(Duration.between(now, tomorrow).toMillis() + 1000L)
                    telemetry.track("app_active")
                }
            }
        }

        // Silent background update check (delayed 5s so it never competes with cold start)
        lifecycleScope.launch {
            delay(5_000L)
            updateManager.checkForUpdate(silent = true)
        }

        setContent {
            val settingsOrNull by preferences.settingsFlow.collectAsState(initial = null)
            val settings = settingsOrNull
            if (settings != null) {
                LaunchedEffect(settings.replayGainMode, settings.gaplessEnabled) {
                    playbackEngine.setReplayGainMode(settings.replayGainMode)
                    playbackEngine.setGaplessEnabled(settings.gaplessEnabled)
                }
                LaunchedEffect(settings.beatGlowEnabled, settings.performanceMode) {
                    playbackEngine.setBeatGlowEnabled(settings.beatGlowEnabled && !settings.performanceMode)
                }
                AuraMusicTheme(performanceMode = settings.performanceMode) {
                    AuraMusicRoot(
                        settings = settings,
                        playbackEngine = playbackEngine,
                        webServer = webServer,
                        telemetry = telemetry,
                        updateManager = updateManager,
                        onExitApp = { finish() }
                    )
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        telemetry.flush()
        val state = playbackEngine.playbackState.value
        val track = state.currentTrack
        if (track != null) {
            lifecycleScope.launch {
                preferences.saveLastPlaybackSession(state)
            }
        }
    }

    private fun restoreLastPlaybackSession() {
        lifecycleScope.launch {
            // Defer ExoPlayer restoration slightly so the first Compose frame renders immediately on TV
            delay(250L)
            val restored = repository.loadLastSessionTracks() ?: return@launch
            val (tracks, posPair) = restored
            if (playbackEngine.playbackState.value.currentTrack == null) {
                playbackEngine.setQueueAndPlay(
                    tracks = tracks,
                    startIndex = posPair.first,
                    startPositionMs = posPair.second,
                    autoPlay = false
                )
            }
        }
    }

    private fun registerUsbHotPlugReceiver() {
        val receiver = UsbMountReceiver(
            onMounted = { path ->
                lifecycleScope.launch {
                    val usbId = "usb_${path.hashCode()}"
                    repository.addAndScanSource(
                        SourceEntity(
                            id = usbId,
                            name = "外接 U 盘",
                            type = SourceType.LOCAL.name,
                            host = path
                        )
                    )
                }
            },
            onUnmounted = { path ->
                lifecycleScope.launch {
                    val usbId = "usb_${path.hashCode()}"
                    repository.syncManager.markSourceOffline(usbId)
                }
            }
        )
        usbReceiver = receiver
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addDataScheme("file")
        }
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onDestroy() {
        usbReceiver?.let { runCatching { unregisterReceiver(it) } }
        webServer.stop()
        super.onDestroy()
    }
}

@UnstableApi
@Composable
private fun AuraMusicRoot(
    settings: UserSettings,
    playbackEngine: AuraPlaybackEngine,
    webServer: AuraWebServer,
    telemetry: TelemetryTracker,
    updateManager: AppUpdateManager,
    onExitApp: () -> Unit
) {
    val libraryViewModel: LibraryViewModel = hiltViewModel()
    val activeTrack by remember(playbackEngine) {
        playbackEngine.playbackState.map { it.currentTrack }.distinctUntilChanged()
    }.collectAsState(initial = null)
    val focusedPalette by libraryViewModel.focusedPalette.collectAsState()
    val recentTracks by libraryViewModel.recentTracks.collectAsState()
    val selectedAlbum by libraryViewModel.selectedAlbum.collectAsState()

    var currentRoute by remember {
        mutableStateOf(
            if (settings.hasCompletedOnboarding) AppRoute.MAIN_SHELL else AppRoute.ONBOARDING_HUB
        )
    }
    var selectedTab by remember { mutableStateOf(TopNavTab.LIBRARY) }
    var topCapsuleVisible by remember { mutableStateOf(true) }
    var toastMessage by remember { mutableStateOf<String?>(null) }
    var lastBackPressMs by remember { mutableLongStateOf(0L) }
    val toastScope = rememberCoroutineScope()

    val showToast: (String, Long) -> Unit = { msg, durationMs ->
        toastScope.launch {
            toastMessage = msg
            delay(durationMs)
            if (toastMessage == msg) toastMessage = null
        }
    }

    val shellFocusRequester = remember { FocusRequester() }
    val libraryContentFocusRequester = remember { FocusRequester() }
    val recentContentFocusRequester = remember { FocusRequester() }
    val settingsRailFocusRequester = remember { FocusRequester() }
    val searchKeypadFocusRequester = remember { FocusRequester() }

    LaunchedEffect(currentRoute) {
        if (currentRoute == AppRoute.MAIN_SHELL) {
            topCapsuleVisible = true
            repeat(8) {
                delay(90L)
                val target = when (selectedTab) {
                    TopNavTab.SETTINGS -> settingsRailFocusRequester
                    TopNavTab.SEARCH -> searchKeypadFocusRequester
                    else -> shellFocusRequester
                }
                if (runCatching { target.requestFocus() }.isSuccess) return@LaunchedEffect
            }
        }
    }

    // Privacy-safe PV tracking across screens and tabs
    LaunchedEffect(currentRoute, selectedTab, selectedAlbum != null) {
        val page = when {
            currentRoute == AppRoute.ONBOARDING_HUB -> "onboarding"
            currentRoute == AppRoute.NOW_PLAYING -> "now_playing"
            selectedAlbum != null -> "album_detail"
            else -> selectedTab.name.lowercase()
        }
        telemetry.trackPageView(page)
    }

    // Privacy-safe playback codec/source tracking (never logs track titles or artists)
    LaunchedEffect(activeTrack?.id) {
        activeTrack?.let { track ->
            telemetry.track(
                "play_start",
                mapOf(
                    "codec" to track.codec,
                    "sourceType" to track.sourceType.name
                )
            )
        }
    }

    // Unobtrusive toast if silent background update check finds a newer release
    val updateState by updateManager.state.collectAsState()
    LaunchedEffect(updateState) {
        val avail = updateState as? UpdateUiState.Available ?: return@LaunchedEffect
        if (!avail.isForced && selectedTab != TopNavTab.SETTINGS) {
            showToast("发现新版本 v${avail.manifest.versionName}，可前往「设置 → 手机遥控与关于」升级", 4500L)
        }
    }

    LaunchedEffect(Unit) {
        playbackEngine.errorEvents.collect { err ->
            telemetry.track("play_error", mapOf("skipped" to (err.skippedTrackTitle != null).toString()))
            showToast(err.message, 3500L)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        when (currentRoute) {
            AppRoute.ONBOARDING_HUB -> {
                OnboardingHubScreen(
                    onOpenLibrary = {
                        selectedTab = TopNavTab.LIBRARY
                        currentRoute = AppRoute.MAIN_SHELL
                    },
                    onOpenManualSettings = {
                        selectedTab = TopNavTab.SETTINGS
                        currentRoute = AppRoute.MAIN_SHELL
                    }
                )
            }

            AppRoute.NOW_PLAYING -> {
                NowPlayingScreen(
                    onBackToLibrary = { currentRoute = AppRoute.MAIN_SHELL }
                )
            }

            AppRoute.MAIN_SHELL -> {
                // Non-library tabs return to Library; Library requires double-back to exit
                BackHandler(enabled = selectedTab != TopNavTab.LIBRARY) {
                    selectedTab = TopNavTab.LIBRARY
                }
                BackHandler(enabled = selectedTab == TopNavTab.LIBRARY && selectedAlbum == null) {
                    val now = System.currentTimeMillis()
                    if (now - lastBackPressMs <= 2_000L) {
                        onExitApp()
                    } else {
                        lastBackPressMs = now
                        showToast("再按一次返回键退出露娜唱片", 2_000L)
                    }
                }

                AmbientBackground(palette = focusedPalette) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = AuraDimens.SafeHorizontal, vertical = AuraDimens.SafeVertical)
                    ) {
                        when (selectedTab) {
                            TopNavTab.LIBRARY -> {
                                val albums by libraryViewModel.albums.collectAsState()
                                val sources by libraryViewModel.sources.collectAsState()
                                val isMultiSource by libraryViewModel.isMultiSourceMode.collectAsState()
                                val selectedSourceId by libraryViewModel.selectedSourceId.collectAsState()
                                val selectedAlbumTracks by libraryViewModel.selectedAlbumTracks.collectAsState()
                                val canContinueListening = activeTrack != null ||
                                    (albums.isNotEmpty() && (recentTracks.isNotEmpty() || settings.lastQueueTrackIds.isNotEmpty()))
                                LibraryHomeScreen(
                                    albums = albums,
                                    sources = sources,
                                    isMultiSourceMode = isMultiSource,
                                    selectedSourceId = selectedSourceId,
                                    canContinueListening = canContinueListening,
                                    selectedAlbum = selectedAlbum,
                                    selectedAlbumTracks = selectedAlbumTracks,
                                    accentColor = focusedPalette.accent,
                                    onSelectSourceFilter = libraryViewModel::selectSourceFilter,
                                    onContinueListening = {
                                        libraryViewModel.continueListening { currentRoute = AppRoute.NOW_PLAYING }
                                    },
                                    onRandomWalk = {
                                        libraryViewModel.randomWalk { currentRoute = AppRoute.NOW_PLAYING }
                                    },
                                    onAlbumFocused = libraryViewModel::onAlbumFocused,
                                    onAlbumClick = libraryViewModel::openAlbumDetail,
                                    onCloseAlbumDetail = libraryViewModel::closeAlbumDetail,
                                    onPlayAlbumTracks = { list, idx ->
                                        libraryViewModel.closeAlbumDetail()
                                        libraryViewModel.playTrackList(list, idx) { currentRoute = AppRoute.NOW_PLAYING }
                                    },
                                    onOpenSettings = { selectedTab = TopNavTab.SETTINGS },
                                    onTopCapsuleVisibilityChange = { topCapsuleVisible = it },
                                    contentFocusRequester = libraryContentFocusRequester
                                )
                            }

                            TopNavTab.RECENT -> {
                                val favoriteTracks by libraryViewModel.favoriteTracks.collectAsState()
                                val playlists by libraryViewModel.playlists.collectAsState()
                                topCapsuleVisible = true
                                RecentAndPlaylistsScreen(
                                    recentTracks = recentTracks,
                                    favoriteTracks = favoriteTracks,
                                    playlists = playlists,
                                    accentColor = focusedPalette.accent,
                                    onPlayTrackList = { list, idx ->
                                        libraryViewModel.playTrackList(list, idx) { currentRoute = AppRoute.NOW_PLAYING }
                                    },
                                    onPlayPlaylist = { plId ->
                                        libraryViewModel.playPlaylist(plId) { currentRoute = AppRoute.NOW_PLAYING }
                                    },
                                    onDeletePlaylist = { plId ->
                                        libraryViewModel.deletePlaylist(plId)
                                        showToast("已删除歌单", 2_000L)
                                    },
                                    onShowHint = { msg -> showToast(msg, 2_500L) },
                                    contentFocusRequester = recentContentFocusRequester
                                )
                            }

                            TopNavTab.SEARCH -> {
                                val allPlayableTracks by libraryViewModel.allPlayableTracks.collectAsState()
                                val searchQuery by libraryViewModel.searchQuery.collectAsState()
                                val searchResults by libraryViewModel.searchResults.collectAsState()
                                topCapsuleVisible = true
                                val pairingUrl by webServer.pairingUrl.collectAsState()
                                SearchScreen(
                                    query = searchQuery,
                                    results = searchResults,
                                    totalLibraryCount = allPlayableTracks.size,
                                    pairingUrl = pairingUrl,
                                    accentColor = focusedPalette.accent,
                                    keypadFocusRequester = searchKeypadFocusRequester,
                                    onAppendChar = libraryViewModel::appendSearchChar,
                                    onBackspace = libraryViewModel::backspaceSearch,
                                    onClear = libraryViewModel::clearSearch,
                                    onPlayResults = { list, idx ->
                                        libraryViewModel.playTrackList(list, idx) { currentRoute = AppRoute.NOW_PLAYING }
                                    }
                                )
                            }

                            TopNavTab.SETTINGS -> {
                                topCapsuleVisible = true
                                SettingsScreen(
                                    accentColor = focusedPalette.accent,
                                    railFocusRequester = settingsRailFocusRequester
                                )
                            }
                        }

                        // Sidebar-free Top Floating Glass Capsule (all 4 tabs route Down into page content)
                        val downTarget = when (selectedTab) {
                            TopNavTab.LIBRARY -> libraryContentFocusRequester
                            TopNavTab.RECENT -> recentContentFocusRequester
                            TopNavTab.SEARCH -> searchKeypadFocusRequester
                            TopNavTab.SETTINGS -> settingsRailFocusRequester
                        }
                        TopFloatingCapsule(
                            visible = topCapsuleVisible,
                            selectedTab = selectedTab,
                            accentColor = focusedPalette.accent,
                            hasActivePlayback = activeTrack != null,
                            onSelectTab = { selectedTab = it },
                            onOpenNowPlaying = { currentRoute = AppRoute.NOW_PLAYING },
                            modifier = Modifier.align(Alignment.TopCenter),
                            focusRequester = shellFocusRequester,
                            downFocusRequester = downTarget
                        )
                    }
                }
            }
        }

        // Global Toast Overlay (NAS sleep / error / double-back exit / playlist feedback)
        AnimatedVisibility(
            visible = toastMessage != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 36.dp)
        ) {
            GlassSurface(style = GlassStyle.Drawer, shape = RoundedCornerShape(999.dp)) {
                Text(
                    text = toastMessage.orEmpty(),
                    style = LocalAuraTypography.current.listTitle,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)
                )
            }
        }
    }

    RequiredUpdateDialog(updateState, updateManager)
}

@Composable
private fun RequiredUpdateDialog(state: UpdateUiState, manager: AppUpdateManager) {
    val manifest = manager.requiredUpdate(state) ?: return
    val scope = rememberCoroutineScope()
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)
    ) {
        GlassSurface(style = GlassStyle.Drawer) {
            Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("请更新至 v${manifest.versionName} 后继续使用", style = LocalAuraTypography.current.listTitle)
                if (state is UpdateUiState.Downloading) {
                    Text("正在下载：${state.progressPercent}%")
                } else {
                    val focus = remember { FocusRequester() }
                    if (state is UpdateUiState.Error) Text(state.message, maxLines = 3)
                    if (state is UpdateUiState.ReadyToInstall) Text("请允许安装应用，并在系统提示时确认安装。")
                    Button(
                        modifier = Modifier.focusRequester(focus),
                        onClick = {
                            if (state is UpdateUiState.ReadyToInstall) {
                                manager.launchSystemInstaller(state.apkFile)
                            } else {
                                scope.launch { manager.downloadAndInstall(manifest) }
                            }
                        }
                    ) {
                        Text(when (state) {
                            is UpdateUiState.ReadyToInstall -> "立即安装"
                            is UpdateUiState.Error -> "重新下载"
                            else -> "立即更新"
                        })
                    }
                    LaunchedEffect(state) { focus.requestFocus() }
                }
            }
        }
    }
}
