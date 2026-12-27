package com.auramusic.tv.core.data.db

import androidx.sqlite.db.SupportSQLiteDatabase
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class MigrationTest {
    @Test fun preservesV1TrackGainAndAddsOnlyMissingColumns() {
        val sql = mutableListOf<String>()
        val type = SupportSQLiteDatabase::class.java
        val db = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            check(method.name == "execSQL")
            sql.add(args[0] as String)
            null
        } as SupportSQLiteDatabase
        MIGRATION_1_2.migrate(db)
        assertEquals(listOf(
            "ALTER TABLE tracks ADD COLUMN clipStartMs INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE tracks ADD COLUMN clipEndMs INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE tracks ADD COLUMN replayGainAlbumDb REAL"
        ), sql)
    }

    @Test fun mapsDefaultsAndClipMetadata() {
        val row = TrackEntity("1","s","LOCAL","f","p","u","t","a","b",100)
        assertEquals(0L, row.toAudioTrack().clipStartMs)
        assertEquals(0L, row.toAudioTrack().clipEndMs)
        assertNull(row.toAudioTrack().replayGainAlbumDb)
        assertNull(row.toAudioTrack().replayGainTrackDb)
        val track = row.copy(clipStartMs = 5, clipEndMs = 105,
            replayGainTrackDb = -3f, replayGainAlbumDb = -2f).toAudioTrack()
        assertEquals(5L, track.clipStartMs)
        assertEquals(105L, track.clipEndMs)
        assertEquals(-3f, track.replayGainTrackDb)
        assertEquals(-2f, track.replayGainAlbumDb)
    }
}
