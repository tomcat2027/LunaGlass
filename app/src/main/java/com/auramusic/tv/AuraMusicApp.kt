package com.auramusic.tv

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.SystemClock
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import com.auramusic.tv.core.data.cache.CoverCacheManager
import com.auramusic.tv.core.data.prefs.AppPreferences
import com.auramusic.tv.core.data.telemetry.TelemetryTracker
import com.auramusic.tv.core.data.update.AppUpdateManager
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import javax.inject.Inject

@HiltAndroidApp
class AuraMusicApp : Application(), SingletonImageLoader.Factory {

    @Inject
    lateinit var coverCacheManager: CoverCacheManager

    @Inject
    lateinit var preferences: AppPreferences

    @Inject
    lateinit var telemetryTracker: TelemetryTracker

    @Inject
    lateinit var appUpdateManager: AppUpdateManager

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        processStartElapsedMs = SystemClock.elapsedRealtime()
        val testDevice = BuildConfig.TEST_BUILD || Build.HARDWARE in setOf("goldfish", "ranchu") ||
            Build.PRODUCT.startsWith("sdk") || Build.MODEL.contains("emulator", ignoreCase = true)
        telemetryTracker.configure(
            versionCode = BuildConfig.VERSION_CODE,
            versionName = BuildConfig.VERSION_NAME,
            endpointUrl = if (testDevice) "" else BuildConfig.TELEMETRY_ENDPOINT
        )
        appUpdateManager.configure(
            versionCode = BuildConfig.VERSION_CODE,
            versionName = BuildConfig.VERSION_NAME,
            defaultManifestUrlsRaw = BuildConfig.UPDATE_MANIFEST_URLS,
            testDevice = testDevice
        )
        detectLowSpecTvAndConfigureDefaults()
    }

    companion object {
        @Volatile
        var processStartElapsedMs: Long = 0L
            private set
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val cacheLimitMb = runBlocking { preferences.settingsFlow.first().cacheLimitMb }
        return coverCacheManager.buildImageLoader(cacheLimitMb)
    }

    /**
     * Automatically detects low-spec Android TV boxes (e.g. <= 2GB RAM or isLowRamDevice)
     * on first launch and enables Performance Mode to guarantee smooth 60fps playback.
     */
    private fun detectLowSpecTvAndConfigureDefaults() {
        appScope.launch {
            val current = preferences.settingsFlow.first()
            if (!current.hasCompletedOnboarding) {
                val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val memInfo = ActivityManager.MemoryInfo()
                am.getMemoryInfo(memInfo)
                val totalRamGb = memInfo.totalMem / (1024.0 * 1024.0 * 1024.0)
                val isLowSpec = am.isLowRamDevice || totalRamGb <= 2.2 || Build.VERSION.SDK_INT < Build.VERSION_CODES.S
                if (isLowSpec) {
                    preferences.setPerformanceMode(true)
                }
            }
        }
    }
}
