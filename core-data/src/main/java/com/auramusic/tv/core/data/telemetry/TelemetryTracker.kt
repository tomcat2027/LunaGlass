package com.auramusic.tv.core.data.telemetry

import android.content.Context
import android.os.Build
import com.auramusic.tv.core.data.prefs.AppPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class TelemetryEvent(
    val event: String,
    val ts: Long,
    val day: String,
    val installId: String,
    val versionCode: Int,
    val versionName: String,
    val props: Map<String, String> = emptyMap()
)

@Serializable
data class TelemetryBatchPayload(
    val app: String = "lunaglass-tv",
    val installId: String,
    val deviceModel: String,
    val androidApi: Int,
    val events: List<TelemetryEvent>
)

/**
 * Pure helper functions for privacy enforcement, ring-buffer capping, and payload serialization.
 * Kept Android-free so JVM unit tests can verify privacy guarantees directly.
 */
object TelemetrySanitizer {
    private val forbiddenKeys = setOf(
        "title", "track", "song", "artist", "album", "filename", "filepath", "path",
        "host", "url", "ip", "username", "user", "password", "pass", "token", "secret"
    )

    fun sanitizeProps(raw: Map<String, String>): Map<String, String> {
        if (raw.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>(raw.size)
        for ((k, v) in raw) {
            val lower = k.trim().lowercase(Locale.US)
            if (lower.isEmpty() || forbiddenKeys.any { lower.contains(it) }) continue
            out[k.trim().take(48)] = v.trim().take(120)
        }
        return out
    }

    fun formatUtcDay(epochMs: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date(epochMs))
    }

    fun trimRingBuffer(lines: List<String>, maxEvents: Int): List<String> {
        if (maxEvents <= 0) return emptyList()
        if (lines.size <= maxEvents) return lines
        return lines.takeLast(maxEvents)
    }

    fun appendEvent(lines: List<String>, item: String, limit: Int, inFlightCount: Int): List<String> =
        lines.take(inFlightCount) + trimRingBuffer(lines.drop(inFlightCount) + item, limit - inFlightCount)
}

/**
 * Lightweight, privacy-first telemetry tracker for Android TV:
 * - Generates a random anonymous installId (UUID) for UV / DAU without collecting hardware IDs.
 * - Strictly strips any PII / media metadata keys before persisting or uploading.
 * - Buffers events in a local JSONL ring buffer (max 500) so offline launches/PVs are never lost.
 * - Skips collection when endpointUrl is blank or user disables telemetry in Settings.
 */
@Singleton
class TelemetryTracker @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: AppPreferences
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val flushMutex = Mutex()
    private data class Upload(val call: Call, val count: Int)
    private var upload: Upload? = null
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    @Volatile
    private var versionCode: Int = 0

    @Volatile
    private var versionName: String = ""

    @Volatile
    private var endpointUrl: String = ""

    private val queueFile: File by lazy {
        File(context.filesDir, "telemetry/events.jsonl").apply {
            parentFile?.mkdirs()
        }
    }

    fun configure(versionCode: Int, versionName: String, endpointUrl: String) {
        this.versionCode = versionCode
        this.versionName = versionName
        this.endpointUrl = endpointUrl.trim()
    }

    suspend fun setEnabled(enabled: Boolean) = mutex.withLock {
        preferences.setTelemetryEnabled(enabled)
        if (!enabled) {
            upload?.call?.cancel()
            upload = null
            writeLinesLocked(emptyList())
        }
    }

    fun track(event: String, props: Map<String, String> = emptyMap()) {
        val cleanName = event.trim().take(64)
        if (cleanName.isEmpty() || endpointUrl.isBlank()) return
        val cleanProps = TelemetrySanitizer.sanitizeProps(props)
        val now = System.currentTimeMillis()
        scope.launch {
            val shouldFlush = mutex.withLock {
                val settings = preferences.settingsFlow.first()
                if (!settings.telemetryEnabled || !settings.hasCompletedOnboarding) return@launch
                val item = TelemetryEvent(
                    event = cleanName,
                    ts = now,
                    day = TelemetrySanitizer.formatUtcDay(now),
                    installId = preferences.ensureInstallId(),
                    versionCode = versionCode,
                    versionName = versionName,
                    props = cleanProps
                )
                val existing = readLinesLocked()
                val updated = TelemetrySanitizer.appendEvent(
                    existing,
                    json.encodeToString(item),
                    MAX_BUFFERED_EVENTS,
                    upload?.count ?: 0
                )
                writeLinesLocked(updated)
                cleanName == "app_launch" || cleanName == "app_active" || updated.size >= AUTO_FLUSH_BATCH_SIZE
            }
            if (shouldFlush) {
                flushInternal()
            }
        }
    }

    fun trackPageView(page: String) {
        track("page_view", mapOf("page" to page))
    }

    fun trackAppLaunch(coldStartMs: Long, screenWidthPx: Int, screenHeightPx: Int) {
        track(
            "app_launch",
            mapOf(
                "coldStartMs" to coldStartMs.coerceAtLeast(0L).toString(),
                "screen" to "${screenWidthPx}x${screenHeightPx}",
                "model" to "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                "api" to Build.VERSION.SDK_INT.toString()
            )
        )
    }

    fun flush() {
        scope.launch { flushInternal() }
    }

    private suspend fun flushInternal() {
        // Coalesce rapid page events while an upload is in flight; leave unsent rows on disk.
        if (!flushMutex.tryLock()) return
        try {
            flushBatch()
        } finally {
            flushMutex.unlock()
        }
    }

    private suspend fun flushBatch() {
        val target = endpointUrl
        if (!target.startsWith("https://")) return
        val pending = mutex.withLock {
            val settings = preferences.settingsFlow.first()
            if (!settings.telemetryEnabled || !settings.hasCompletedOnboarding) return
            val lines = readLinesLocked().take(MAX_UPLOAD_BATCH_SIZE)
            val events = lines.mapNotNull { line ->
                runCatching { json.decodeFromString<TelemetryEvent>(line) }.getOrNull()
            }
            if (events.isEmpty()) return
            val payload = TelemetryBatchPayload(
                installId = preferences.ensureInstallId(),
                deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                androidApi = Build.VERSION.SDK_INT,
                events = events
            )
            val request = Request.Builder()
                .url(target)
                .post(json.encodeToString(payload).toRequestBody(JSON_MEDIA_TYPE))
                .header("User-Agent", "LunaGlass-TV/$versionName")
                .build()
            Upload(httpClient.newCall(request), lines.size).also { upload = it }
        }

        val succeeded = runCatching {
            pending.call.execute().use { resp -> resp.isSuccessful }
        }.getOrDefault(false)

        mutex.withLock {
            if (upload !== pending) return
            upload = null
            if (succeeded) {
                val current = readLinesLocked()
                writeLinesLocked(current.drop(pending.count))
            }
        }
    }

    private fun readLinesLocked(): List<String> {
        if (!queueFile.exists()) return emptyList()
        return runCatching {
            queueFile.readLines().filter { it.isNotBlank() }
        }.getOrDefault(emptyList())
    }

    private fun writeLinesLocked(lines: List<String>) {
        runCatching {
            if (lines.isEmpty()) {
                if (queueFile.exists()) queueFile.writeText("")
            } else {
                queueFile.writeText(lines.joinToString("\n") + "\n")
            }
        }
    }

    companion object {
        const val MAX_BUFFERED_EVENTS = 500
        private const val AUTO_FLUSH_BATCH_SIZE = 20
        private const val MAX_UPLOAD_BATCH_SIZE = 50
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
