package com.auramusic.tv.core.data.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.auramusic.tv.core.data.prefs.AppPreferences
import com.auramusic.tv.core.data.telemetry.TelemetryTracker
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Dual-compatible update manifest supporting both:
 * - Static Nginx `latest.json` (packageName, versionCode, versionName, minSdk, fileSize, sha256, apkUrl/apkUrls, changelog)
 * - HomeTV public update API (`/api/v2/public/updates/music`: downloadUrl, sizeBytes, releaseNotes)
 */
@Serializable
data class UpdateManifest(
    val packageName: String = "",
    val versionCode: Int,
    val versionName: String,
    val minSdk: Int = 26,
    val minSupportedCode: Int = 0,
    val forceUpdate: Boolean = false,
    val fileSize: Long = 0L,
    val sizeBytes: Long = 0L,
    val sha256: String = "",
    val apkUrls: List<String> = emptyList(),
    val apkUrl: String = "",
    val downloadUrl: String = "",
    val changelog: List<String> = emptyList(),
    val releaseNotes: String = ""
) {
    fun resolvedApkUrls(): List<String> {
        val merged = LinkedHashSet<String>()
        apkUrls.forEach { u -> u.trim().takeIf(::isHttpUrl)?.let(merged::add) }
        apkUrl.trim().takeIf(::isHttpUrl)?.let(merged::add)
        downloadUrl.trim().takeIf(::isHttpUrl)?.let(merged::add)
        return merged.toList()
    }

    /** Only real http(s) URLs are downloadable; "httpfoo" is not a URL scheme. */
    private fun isHttpUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    fun resolvedFileSize(): Long = when {
        fileSize > 0L -> fileSize
        sizeBytes > 0L -> sizeBytes
        else -> 0L
    }

    fun resolvedChangelog(): List<String> {
        if (changelog.isNotEmpty()) return changelog
        return releaseNotes.lines().map { it.trim() }.filter { it.isNotEmpty() }
    }
}

sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data object NotConfigured : UpdateUiState
    data class UpToDate(val currentVersionName: String) : UpdateUiState
    data class Available(val manifest: UpdateManifest, val isForced: Boolean = false) : UpdateUiState
    data class Downloading(val manifest: UpdateManifest, val progressPercent: Int) : UpdateUiState
    data class ReadyToInstall(val manifest: UpdateManifest, val apkFile: File) : UpdateUiState
    data class Error(val message: String, val requiredUpdate: UpdateManifest? = null) : UpdateUiState
}

internal fun UpdateUiState.afterDismiss(): UpdateUiState = when (this) {
    is UpdateUiState.Available -> if (isForced) this else UpdateUiState.Idle
    is UpdateUiState.Error -> if (requiredUpdate != null) this else UpdateUiState.Idle
    else -> this
}

/**
 * Pure helper logic for update manifest parsing, compatibility checks, HTML-wall detection,
 * and SHA-256 verification. Kept Android-free for fast JVM unit tests.
 */
object UpdateVerification {
    // coerceInputValues: update APIs may send explicit nulls for optional fields (sha256,
    // changelog, apkUrls, releaseNotes...); those should fall back to the manifest defaults
    // instead of failing the whole update check.
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    fun parseManifest(raw: String): Result<UpdateManifest> = runCatching {
        val trimmed = raw.trim()
        require(!trimmed.startsWith("<")) { "Response looks like HTML rather than JSON" }
        json.decodeFromString<UpdateManifest>(trimmed)
    }

    fun isCompatibleNewerVersion(
        currentPackageName: String,
        currentVersionCode: Int,
        currentSdkInt: Int,
        manifest: UpdateManifest
    ): Boolean {
        if (manifest.packageName.isNotBlank() && manifest.packageName.trim() != currentPackageName) {
            return false
        }
        if (manifest.minSdk > 0 && currentSdkInt < manifest.minSdk) {
            return false
        }
        return manifest.versionCode > currentVersionCode && manifest.resolvedApkUrls().isNotEmpty()
    }

    /**
     * Whether the offered update must not be dismissed. [minSupportedCode] is the oldest
     * versionCode still allowed to run; [UpdateManifest.forceUpdate] marks a release as mandatory.
     * A forced update only makes sense when the manifest actually offers a newer build than the
     * installed one (otherwise there is nothing to install and the user would be trapped).
     */
    fun isForceUpdateRequired(currentVersionCode: Int, manifest: UpdateManifest): Boolean {
        if (manifest.versionCode <= currentVersionCode) return false
        if (manifest.forceUpdate) return true
        return manifest.minSupportedCode > 0 && currentVersionCode < manifest.minSupportedCode
    }

    fun isLikelyHtmlContentType(contentType: String?): Boolean {
        if (contentType.isNullOrBlank()) return false
        return contentType.lowercase().contains("text/html")
    }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun sha256BytesHex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun verifySha256(actualHex: String, expectedHex: String): Boolean {
        val cleanExpected = expectedHex.trim().lowercase()
        if (cleanExpected.isEmpty()) return true
        return actualHex.trim().lowercase() == cleanExpected
    }

    fun splitUrls(raw: String): List<String> =
        raw.split(",", "\n", ";")
            .map { it.trim() }
            .filter {
                it.startsWith("http://", ignoreCase = true) ||
                    it.startsWith("https://", ignoreCase = true)
            }
            .distinct()
}

/**
 * HomeTV-grade multi-source fallback OTA updater for Android TV:
 * 1. Tries configured manifest URLs in order (`https://mymusic.enlibb.cn/latest.json` in production).
 * 2. Validates packageName, minSdk, and versionCode before offering an upgrade.
 * 3. Downloads APK with automatic mirror fallback and HTML login-wall rejection.
 * 4. Runs 5-layer verification before launching system installer:
 *    - Exact file byte size (if declared in manifest)
 *    - SHA-256 digest (if declared in manifest)
 *    - Archive packageName == installed packageName
 *    - Archive versionCode >= manifest.versionCode
 *    - Archive signing certificate SHA-256 matches the currently installed app's certificate
 */
@Singleton
class AppUpdateManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: AppPreferences,
    private val telemetry: TelemetryTracker
) {
    private val _state = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    @Volatile
    private var currentVersionCode: Int = 0

    @Volatile
    private var currentVersionName: String = ""

    @Volatile
    private var defaultManifestUrls: List<String> = emptyList()

    private val manifestClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val downloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private var testDownload = false

    fun configure(versionCode: Int, versionName: String, defaultManifestUrlsRaw: String, testDevice: Boolean = false) {
        testDownload = testDevice
        this.currentVersionCode = versionCode
        this.currentVersionName = versionName
        this.defaultManifestUrls = UpdateVerification.splitUrls(defaultManifestUrlsRaw)
    }

    fun dismissPrompt() {
        _state.update { it.afterDismiss() }
    }

    private fun isForced(manifest: UpdateManifest) =
        UpdateVerification.isForceUpdateRequired(currentVersionCode, manifest)

    // Keep the prompt active during download and when returning from the system installer.
    fun requiredUpdate(state: UpdateUiState): UpdateManifest? = when (state) {
        is UpdateUiState.Available -> state.manifest.takeIf { state.isForced }
        is UpdateUiState.Downloading -> state.manifest.takeIf(::isForced)
        is UpdateUiState.ReadyToInstall -> state.manifest.takeIf(::isForced)
        is UpdateUiState.Error -> state.requiredUpdate
        else -> null
    }

    private val operation = Mutex()

    suspend fun checkForUpdate(silent: Boolean = false): UpdateUiState {
        if (silent && operation.isLocked) return state.value
        return operation.withLock {
            val current = state.value
            if (requiredUpdate(current) != null || (silent && current !is UpdateUiState.Idle)) {
                current
            } else {
                checkManifest(silent)
            }
        }
    }

    private suspend fun checkManifest(silent: Boolean): UpdateUiState = withContext(Dispatchers.IO) {
        val customUrl = preferences.settingsFlow.first().customUpdateManifestUrl
        val candidates = buildList {
            if (customUrl.startsWith("http")) add(customUrl)
            addAll(defaultManifestUrls)
        }.distinct()

        if (candidates.isEmpty()) {
            val result = if (silent) UpdateUiState.Idle else UpdateUiState.NotConfigured
            _state.value = result
            return@withContext result
        }

        if (!silent) {
            _state.value = UpdateUiState.Checking
        }

        var lastError: String? = null
        var parsedManifest: UpdateManifest? = null

        for (url in candidates) {
            val attempt = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "LunaGlass-TV/$currentVersionName")
                    .header("Cache-Control", "no-cache")
                    .build()
                manifestClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    if (UpdateVerification.isLikelyHtmlContentType(resp.header("Content-Type"))) {
                        error("HTML response (blocked or login wall)")
                    }
                    val body = resp.body?.string().orEmpty()
                    UpdateVerification.parseManifest(body).getOrThrow()
                }
            }
            if (attempt.isSuccess) {
                parsedManifest = attempt.getOrNull()
                break
            } else {
                val err = attempt.exceptionOrNull()
                if (err is CancellationException) throw err
                lastError = err?.message
            }
        }

        val manifest = parsedManifest
        if (manifest == null) {
            telemetry.track("update_check", mapOf("result" to "error"))
            val errState = if (silent) UpdateUiState.Idle else UpdateUiState.Error("检查更新失败：${lastError ?: "网络不可达"}")
            _state.value = errState
            return@withContext errState
        }

        if (UpdateVerification.isCompatibleNewerVersion(
                currentPackageName = context.packageName,
                currentVersionCode = currentVersionCode,
                currentSdkInt = Build.VERSION.SDK_INT,
                manifest = manifest
            )
        ) {
            telemetry.track(
                "update_check",
                mapOf("result" to "available", "targetCode" to manifest.versionCode.toString())
            )
            val avail = UpdateUiState.Available(manifest, isForced = isForced(manifest))
            _state.value = avail
            avail
        } else {
            telemetry.track("update_check", mapOf("result" to "up_to_date"))
            val upToDate = if (silent) UpdateUiState.Idle else UpdateUiState.UpToDate(currentVersionName)
            _state.value = upToDate
            upToDate
        }
    }

    suspend fun downloadAndInstall(manifest: UpdateManifest) {
        if (!operation.tryLock()) return
        try {
            downloadVerifiedPackage(manifest)
        } catch (cancelled: CancellationException) {
            // The dialog scope can be cancelled when Android recreates the activity.
            _state.update { current ->
                if (current is UpdateUiState.Downloading) {
                    UpdateUiState.Available(current.manifest, isForced(current.manifest))
                } else current
            }
            throw cancelled
        } finally {
            operation.unlock()
        }
    }

    private suspend fun downloadVerifiedPackage(manifest: UpdateManifest) = withContext(Dispatchers.IO) {
        val urls = manifest.resolvedApkUrls()
        if (urls.isEmpty()) {
            _state.value = UpdateUiState.Error("更新清单未提供有效的 APK 下载地址", requiredUpdate(_state.value))
            return@withContext
        }

        telemetry.track(
            "update_download_start",
            mapOf("targetCode" to manifest.versionCode.toString())
        )
        _state.value = UpdateUiState.Downloading(manifest, 0)

        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        updatesDir.listFiles()?.forEach { old -> runCatching { old.delete() } }

        val targetApk = File(updatesDir, "lunaglass-${manifest.versionCode}.apk")
        var lastError: String? = null
        var downloaded = false

        for ((idx, url) in urls.withIndex()) {
            val attempt = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "LunaGlass-TV/$currentVersionName")
                    .apply { if (testDownload) header("X-LunaGlass-Test", "1") }
                    .build()
                downloadClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    if (UpdateVerification.isLikelyHtmlContentType(resp.header("Content-Type"))) {
                        error("下载源返回了网页而非 APK")
                    }
                    val body = resp.body ?: error("空响应体")
                    val totalBytes = body.contentLength()
                    var downloadedBytes = 0L
                    var lastReportedPct = -1

                    body.byteStream().use { input ->
                        FileOutputStream(targetApk).use { output ->
                            val buffer = ByteArray(32 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read <= 0) break
                                downloadedBytes += read
                                val declaredSize = manifest.resolvedFileSize()
                                if (declaredSize > 0 && downloadedBytes > declaredSize) error("安装包超过清单声明大小")
                                output.write(buffer, 0, read)
                                val expectedTotal = if (totalBytes > 0L) totalBytes else declaredSize
                                if (expectedTotal > 0L) {
                                    val pct = ((downloadedBytes * 100L) / expectedTotal).toInt().coerceIn(0, 99)
                                    if (pct != lastReportedPct) {
                                        lastReportedPct = pct
                                        _state.value = UpdateUiState.Downloading(manifest, pct)
                                    }
                                }
                            }
                        }
                    }
                }
                verifyDownloadedApk(targetApk, manifest)
            }

            if (attempt.isSuccess) {
                downloaded = true
                telemetry.track(
                    "update_download_complete",
                    mapOf(
                        "targetCode" to manifest.versionCode.toString(),
                        "mirrorIndex" to idx.toString()
                    )
                )
                break
            } else {
                val err = attempt.exceptionOrNull()
                runCatching { targetApk.delete() }
                if (err is CancellationException) throw err
                lastError = err?.message
            }
        }

        if (!downloaded) {
            telemetry.track(
                "update_download_failed",
                mapOf("targetCode" to manifest.versionCode.toString())
            )
            _state.value = UpdateUiState.Error("安装包校验或下载失败：${lastError ?: "所有线路均不可用"}", requiredUpdate(_state.value))
            return@withContext
        }

        _state.value = UpdateUiState.ReadyToInstall(manifest, targetApk)
        withContext(Dispatchers.Main) {
            launchSystemInstaller(targetApk)
        }
    }

    /**
     * 5-layer APK integrity verification modeled after HomeTV's UpdateManager:
     * 1. Minimum / exact byte size
     * 2. SHA-256 digest
     * 3. Archive packageName matches current app
     * 4. Archive versionCode >= manifest.versionCode
     * 5. Archive signing certificate matches installed app's certificate
     */
    private fun verifyDownloadedApk(apkFile: File, manifest: UpdateManifest) {
        if (!apkFile.exists() || apkFile.length() < 1024 * 100L) {
            error("下载文件异常过小")
        }
        val expectedSize = manifest.resolvedFileSize()
        if (expectedSize > 0L && apkFile.length() != expectedSize) {
            error("安装包大小不匹配（预期 $expectedSize 字节，实际 ${apkFile.length()} 字节）")
        }
        val actualHash = UpdateVerification.sha256Hex(apkFile)
        if (!UpdateVerification.verifySha256(actualHash, manifest.sha256)) {
            error("安装包 SHA-256 校验未通过")
        }

        val pm = context.packageManager
        val archiveInfo = readPackageArchiveInfo(pm, apkFile.absolutePath)
            ?: error("无法解析下载的 APK 安装包")

        if (archiveInfo.packageName != context.packageName) {
            error("安装包包名不匹配（${archiveInfo.packageName}）")
        }
        val archiveVersionCode = PackageInfoCompat.getLongVersionCode(archiveInfo)
        if (archiveVersionCode < manifest.versionCode.toLong()) {
            error("安装包版本号（$archiveVersionCode）低于清单声明（${manifest.versionCode}）")
        }

        val installedCerts = readInstalledCertDigests(pm, context.packageName)
        val archiveCerts = extractCertDigests(archiveInfo)
        if (installedCerts.intersect(archiveCerts).isEmpty()) {
            error("安装包签名与当前版本不一致，已中止安装")
        }
    }

    @Suppress("DEPRECATION")
    private fun readPackageArchiveInfo(pm: PackageManager, apkPath: String): PackageInfo? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                apkPath,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNATURES)
        }
    }

    @Suppress("DEPRECATION")
    private fun readInstalledCertDigests(pm: PackageManager, pkg: String): Set<String> {
        val info = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    pkg,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
            }
        }.getOrNull() ?: return emptySet()
        return extractCertDigests(info)
    }

    @Suppress("DEPRECATION")
    private fun extractCertDigests(info: PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo
            if (signingInfo != null) {
                if (signingInfo.hasMultipleSigners()) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo.signingCertificateHistory
                }
            } else {
                emptyArray()
            }
        } else {
            info.signatures ?: emptyArray()
        }
        return sigs.map { UpdateVerification.sha256BytesHex(it.toByteArray()) }.toSet()
    }

    fun launchSystemInstaller(apkFile: File): Boolean {
        return runCatching {
            if (!context.packageManager.canRequestPackageInstalls()) {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(permIntent)
                return false
            }
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(installIntent)
            true
        }.getOrElse { err ->
            _state.value = UpdateUiState.Error("拉起系统安装器失败：${err.message ?: "请检查安装权限"}", requiredUpdate(_state.value))
            false
        }
    }
}
