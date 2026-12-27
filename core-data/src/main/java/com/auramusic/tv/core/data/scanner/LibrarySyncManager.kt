package com.auramusic.tv.core.data.scanner

import androidx.room.withTransaction
import com.auramusic.tv.core.audio.model.SourceType
import com.auramusic.tv.core.data.db.AuraDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import com.auramusic.tv.core.data.db.SourceDao
import com.auramusic.tv.core.data.db.SourceEntity
import com.auramusic.tv.core.data.db.TrackDao
import com.auramusic.tv.core.data.db.TrackEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.Serializable
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class ScanProgress(
    val isScanning: Boolean = false,
    val sourceId: String? = null,
    val sourceName: String = "",
    val scannedCount: Int = 0,
    val currentItem: String = "",
    val lastError: String? = null
)

@Serializable
data class TagEnrichmentProgress(
    val isEnriching: Boolean = false,
    val sourceId: String? = null,
    val enrichedCount: Int = 0,
    val pendingCount: Int = 0
)

@Singleton
class LibrarySyncManager @Inject constructor(
    private val database: AuraDatabase,
    private val sourceDao: SourceDao,
    private val trackDao: TrackDao,
    private val localScanner: LocalScanner,
    private val subsonicClient: SubsonicClient,
    private val smbScanner: SmbScanner,
    private val webDavScanner: WebDavScanner
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _scanProgress = MutableStateFlow(ScanProgress())
    val scanProgress: StateFlow<ScanProgress> = _scanProgress.asStateFlow()

    /** WebDAV stage-2 lazy tag enrichment progress (idle / playback time). */
    private val _tagEnrichmentProgress = MutableStateFlow(TagEnrichmentProgress())
    val tagEnrichmentProgress: StateFlow<TagEnrichmentProgress> = _tagEnrichmentProgress.asStateFlow()

    /**
     * Test seam: local JVM tests cannot build a Room database, so they replace this runner with
     * an inline implementation. Production uses Room's real transaction wrapper.
     */
    internal var transactionRunner: SyncTransactionRunner = object : SyncTransactionRunner {
        override suspend fun <R> run(block: suspend () -> R): R = database.withTransaction(block)
    }

    private val enrichmentMutex = Mutex()
    private val scanning = ConcurrentHashMap.newKeySet<SourceEntity>()
    private val enriching = ConcurrentHashMap.newKeySet<String>()

    suspend fun testConnection(source: SourceEntity): Result<String> {
        val normalized = SourceUrlNormalizer.normalize(source)
        return when (runCatching { SourceType.valueOf(normalized.type) }.getOrNull()) {
            SourceType.SUBSONIC -> subsonicClient.ping(normalized)
            SourceType.SMB -> smbScanner.testConnection(normalized)
            SourceType.WEBDAV -> webDavScanner.testConnection(normalized)
            SourceType.LOCAL -> {
                if (normalized.host == LocalScanner.AUTO_LOCAL_AND_USB) {
                    Result.success("本机与外接 U 盘可用")
                } else {
                    val dir = java.io.File(normalized.host)
                    if (dir.exists() && dir.isDirectory) Result.success("本地目录可用") else Result.failure(IllegalStateException("目录不存在"))
                }
            }
            null -> Result.failure(IllegalArgumentException("不支持的音源类型: ${normalized.type}"))
        }
    }

    fun triggerScan(source: SourceEntity) {
        if (!scanning.add(source)) return
        scope.launch {
            try {
                scanSourceNow(SourceUrlNormalizer.normalize(source))
            } finally {
                scanning.remove(source)
            }
        }
    }

    suspend fun scanSourceNow(source: SourceEntity) {
        _scanProgress.value = ScanProgress(
            isScanning = true,
            sourceId = source.id,
            sourceName = source.name,
            scannedCount = 0,
            currentItem = "正在连接音源..."
        )

        // Conflate progress on fast filesystems without losing the final count.
        var lastUpdate = 0L
        fun report(count: Int, item: String) {
            val now = System.nanoTime()
            if (lastUpdate != 0L && now - lastUpdate < 80_000_000L) return
            lastUpdate = now
            _scanProgress.value = ScanProgress(true, source.id, source.name, count, item)
        }
        var persisting = false
        try {
            val type = SourceType.valueOf(source.type)
            val tracks = when (type) {
                SourceType.LOCAL -> localScanner.scanDirectory(source, ::report)
                SourceType.SUBSONIC -> subsonicClient.syncLibrary(source, ::report)
                SourceType.SMB -> smbScanner.scan(source, ::report)
                SourceType.WEBDAV -> webDavScanner.scanStageOneDirectoryTree(source, ::report)
            }

            persisting = true
            val visibleCount = transactionRunner.run {
                // Deletion, offline events and later configuration changes supersede a slow scan.
                // Sync statistics (trackCount/lastSyncedAt) are written by scans themselves and
                // must not make a rescan with a slightly stale SourceEntity snapshot look stale.
                if (sourceDao.getSourceById(source.id)?.matchesScanTarget(source) != true) return@run null
                if (tracks.isNotEmpty()) {
                    trackDao.setSourceOfflineHidden(source.id, hidden = false)
                    for (batch in tracks.asSequence().chunked(400)) {
                        val old = trackDao.getTracksByIds(batch.map { it.id }).associateBy { it.id }
                        val changed = batch.mapNotNull { fresh ->
                            val previous = old[fresh.id]
                            fresh.mergeScan(previous).takeUnless { it == previous }
                        }
                        if (changed.isNotEmpty()) trackDao.upsertAll(changed)
                    }
                }
                val count = trackDao.countVisibleBySource(source.id)
                sourceDao.updateSyncStats(source.id, count, System.currentTimeMillis())
                count
            }
            if (visibleCount == null) {
                if (_scanProgress.value.sourceId == source.id) _scanProgress.value = ScanProgress()
                return
            }

            _scanProgress.value = ScanProgress(
                isScanning = false,
                sourceId = source.id,
                sourceName = source.name,
                scannedCount = visibleCount,
                currentItem = "扫描完成"
            )

            // WebDAV two-stage scraping: after the fast directory tree is persisted, enrich the
            // remaining tagsEnriched = false rows lazily in the background while the TV is idle.
            if (SourceType.valueOf(source.type) == SourceType.WEBDAV) {
                triggerLazyTagEnrichment(source)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Exception) {
            // A disk error must not hide the previous library or cause a second failing write.
            if (!persisting) {
                try {
                    transactionRunner.run {
                        if (sourceDao.getSourceById(source.id)?.matchesScanTarget(source) == true) {
                            sourceDao.setOnlineStatus(source.id, isOnline = false)
                            trackDao.setSourceOfflineHidden(source.id, hidden = true)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // The database is unavailable. Still publish a terminal scan state.
                }
            }
            _scanProgress.value = ScanProgress(
                isScanning = false,
                sourceId = source.id,
                sourceName = source.name,
                lastError = t.message ?: "曲库同步失败，请检查音源或存储空间"
            )
        } finally {
            // External cancellation skips the catch branches that write a terminal state. Never
            // leave the UI stuck on "scanning"; successful/failed scans already set isScanning=false.
            val current = _scanProgress.value
            if (current.isScanning && current.sourceId == source.id) {
                _scanProgress.value = current.copy(
                    isScanning = false,
                    lastError = current.lastError ?: "扫描已取消"
                )
            }
        }
    }

    /**
     * Queues WebDAV stage-2 lazy tag enrichment. Safe to call repeatedly (scan completion, playback
     * start, idle reconnect): a [Mutex] guarantees only one enrichment worker runs at a time.
     */
    fun triggerLazyTagEnrichment(source: SourceEntity) {
        if (runCatching { SourceType.valueOf(source.type) }.getOrNull() != SourceType.WEBDAV) return
        if (!enriching.add(source.id)) return
        scope.launch {
            try {
                enrichmentMutex.withLock { enrichPendingWebDavTags(source) }
            } finally {
                enriching.remove(source.id)
            }
        }
    }

    /**
     * Enriches `tagsEnriched = false` WebDAV tracks in small batches via HTTP Range reads
     * (≤64KB header per file). A failed header is eligible again next pass, without
     * blocking later files. Only invalidate Room observers once per completed batch.
     */
    private suspend fun enrichPendingWebDavTags(source: SourceEntity, batchSize: Int = 20) {
        var total = 0
        var cursor = ""
        try {
            while (true) {
                val pending = trackDao.getUnenrichedTracks(source.id, cursor, batchSize)
                if (pending.isEmpty()) break
                cursor = pending.last().filePath
                _tagEnrichmentProgress.value = TagEnrichmentProgress(true, source.id, total, pending.size)
                val updates = mutableListOf<TrackEntity>()
                webDavScanner.enrichPendingTracks(source, pending) { updates.add(it) }
                if (updates.isNotEmpty()) {
                    total += transactionRunner.run {
                        updates.sumOf { t ->
                            trackDao.updateTags(t.id, t.filePath, t.title, t.artist, t.album,
                                t.durationMs, t.bitDepth, t.sampleRateHz, t.replayGainTrackDb, t.replayGainAlbumDb)
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Leave pending rows untouched for a later retry.
        } finally {
            _tagEnrichmentProgress.value = TagEnrichmentProgress(false, source.id, total)
        }
    }

    /**
     * Playback-time hook: when a not-yet-enriched WebDAV track starts playing, kick off the
     * background enrichment for that source.
     */
    suspend fun enrichOnPlayback(trackId: String) {
        try {
            val track = trackDao.getTrackById(trackId) ?: return
            if (track.sourceType != SourceType.WEBDAV.name || track.tagsEnriched) return
            val source = sourceDao.getSourceById(track.sourceId) ?: return
            triggerLazyTagEnrichment(source)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Best-effort playback hook; ignore transient DB errors.
        }
    }

    suspend fun markSourceOffline(sourceId: String) = transactionRunner.run {
        sourceDao.setOnlineStatus(sourceId, isOnline = false)
        trackDao.setSourceOfflineHidden(sourceId, hidden = true)
    }

    suspend fun markSourceOnline(sourceId: String) = transactionRunner.run {
        sourceDao.setOnlineStatus(sourceId, isOnline = true)
        trackDao.setSourceOfflineHidden(sourceId, hidden = false)
    }
}

internal fun TrackEntity.mergeScan(previous: TrackEntity?): TrackEntity {
    if (previous == null || previous.sourceId != sourceId || previous.filePath != filePath) return this
    return copy(
        isFavorite = previous.isFavorite,
        embeddedLyrics = embeddedLyrics ?: previous.embeddedLyrics,
        addedAt = previous.addedAt
    )
}

/** Executes a block atomically; the default implementation delegates to Room's withTransaction. */
internal interface SyncTransactionRunner {
    suspend fun <R> run(block: suspend () -> R): R
}

/**
 * Whether [other] still describes the same scan target (user configuration + online state).
 * Transient sync statistics written after a scan are intentionally ignored so a rescan triggered
 * with a snapshot captured before the previous scan completed is not discarded.
 */
internal fun SourceEntity.matchesScanTarget(other: SourceEntity): Boolean =
    id == other.id &&
        name == other.name &&
        type == other.type &&
        host == other.host &&
        port == other.port &&
        shareOrRootPath == other.shareOrRootPath &&
        username == other.username &&
        password == other.password &&
        domain == other.domain &&
        isOnline == other.isOnline
