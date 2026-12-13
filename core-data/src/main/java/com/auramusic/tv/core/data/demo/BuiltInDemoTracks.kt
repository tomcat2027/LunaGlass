package com.auramusic.tv.core.data.demo

import com.auramusic.tv.core.audio.model.AudioTrack
import com.auramusic.tv.core.audio.model.SourceType

/**
 * 4 built-in public-domain demo tracks (60–90s excerpts, 16-bit/44.1kHz FLAC, 44100 Hz) with
 * distinct cover color palettes and synced .lrc caption timelines that fit the real audio length.
 *
 * Sources: Musopen Kickstarter Project recordings, released under the Public Domain Mark 1.0
 * (see the `NOTICE` file at the repository root for full provenance and license text).
 *
 * Lets first-time users experience the 4K ambient vinyl stage immediately without storage
 * permissions. Automatically hidden once any external source indexes real tracks (re-enableable
 * in Settings).
 */
object BuiltInDemoTracks {

    const val DEMO_SOURCE_ID = "builtin-demo"

    val tracks: List<AudioTrack> = listOf(
        AudioTrack(
            id = "demo-bach-goldberg-aria",
            sourceId = DEMO_SOURCE_ID,
            sourceType = SourceType.DEMO,
            filePath = "/demo/demo_01.flac",
            streamUri = "asset:///demo/demo_01.flac",
            title = "Goldberg Variations: Aria",
            artist = "Shelley Katz",
            album = "Bach: Goldberg Variations",
            durationMs = 69_600L,
            coverUri = "file:///android_asset/demo/cover_01_midnight_vinyl.png",
            codec = "FLAC",
            bitDepth = 16,
            sampleRateHz = 44100,
            fallbackPrimaryColor = 0xFF1E3A5F,
            fallbackSecondaryColor = 0xFF4B2848,
            fallbackAccentColor = 0xFF3E8E9E,
            embeddedLyrics = """
                [00:00.00]Goldberg Variations, BWV 988 · Aria
                [00:08.70]A quiet sarabande walks over a patient bass line
                [00:17.40]Each ornament placed like a stroke of candlelight
                [00:26.10]The first eight bars return, softer than before
                [00:34.80]No hurry — the room breathes with the cadence
                [00:43.50]Thirty variations will grow from this single seed
                [00:52.20]Shelley Katz lets the final chord ring on
                [01:00.90]Hold the silence that follows the last note
            """.trimIndent()
        ),
        AudioTrack(
            id = "demo-grieg-morning-mood",
            sourceId = DEMO_SOURCE_ID,
            sourceType = SourceType.DEMO,
            filePath = "/demo/demo_02.flac",
            streamUri = "asset:///demo/demo_02.flac",
            title = "Morning Mood (Peer Gynt)",
            artist = "Czech National Symphony Orchestra",
            album = "Grieg: Peer Gynt Suite No. 1",
            durationMs = 66_000L,
            coverUri = "file:///android_asset/demo/cover_02_amber_rain.png",
            codec = "FLAC",
            bitDepth = 16,
            sampleRateHz = 44100,
            fallbackPrimaryColor = 0xFF6B3A1E,
            fallbackSecondaryColor = 0xFF2E1E16,
            fallbackAccentColor = 0xFFD48842,
            embeddedLyrics = """
                [00:00.00]Peer Gynt Suite No. 1 · Morning Mood
                [00:08.25]A flute threads first light through the valley
                [00:16.50]Strings answer, warm as sunrise on the fjord
                [00:24.75]The theme breathes in and out, unhurried
                [00:33.00]Oboe and flute trade the melody like birds
                [00:41.25]Horns lift the horizon a shade brighter
                [00:49.50]Morning settles over the whole orchestra
                [00:57.75]One last phrase, then stillness
            """.trimIndent()
        ),
        AudioTrack(
            id = "demo-mozart-k465-andante",
            sourceId = DEMO_SOURCE_ID,
            sourceType = SourceType.DEMO,
            filePath = "/demo/demo_03.flac",
            streamUri = "asset:///demo/demo_03.flac",
            title = "Andante cantabile (K. 465)",
            artist = "Musopen String Quartet",
            album = "Mozart: String Quartet No. 19, K. 465",
            durationMs = 66_000L,
            coverUri = "file:///android_asset/demo/cover_03_emerald_tide.png",
            codec = "FLAC",
            bitDepth = 16,
            sampleRateHz = 44100,
            fallbackPrimaryColor = 0xFF144D44,
            fallbackSecondaryColor = 0xFF0E2938,
            fallbackAccentColor = 0xFF2DA88E,
            embeddedLyrics = """
                [00:00.00]String Quartet No. 19, K. 465 · II. Andante cantabile
                [00:08.25]A slow chord blooms in the key of C
                [00:16.50]First violin sings, three voices listen
                [00:24.75]The cello answers from the low register
                [00:33.00]Inner parts weave a gentle counterpoint
                [00:41.25]Harmony leans toward a distant minor
                [00:49.50]The quartet breathes as one body
                [00:57.75]The phrase closes, leaving air behind
            """.trimIndent()
        ),
        AudioTrack(
            id = "demo-smetana-vltava",
            sourceId = DEMO_SOURCE_ID,
            sourceType = SourceType.DEMO,
            filePath = "/demo/demo_04.flac",
            streamUri = "asset:///demo/demo_04.flac",
            title = "Vltava (The Moldau)",
            artist = "Czech National Symphony Orchestra",
            album = "Smetana: Má vlast",
            durationMs = 66_000L,
            coverUri = "file:///android_asset/demo/cover_04_crimson_velvet.png",
            codec = "FLAC",
            bitDepth = 16,
            sampleRateHz = 44100,
            fallbackPrimaryColor = 0xFF5E1B2B,
            fallbackSecondaryColor = 0xFF281224,
            fallbackAccentColor = 0xFFC94C62,
            embeddedLyrics = """
                [00:00.00]Má vlast · Vltava (The Moldau)
                [00:08.25]Two harps ripple like springs in the forest
                [00:16.50]Flutes become the river, gathering speed
                [00:24.75]Strings widen the current under open sky
                [00:33.00]The stream flows past meadows and mills
                [00:41.25]Each instrument adds a tributary
                [00:49.50]The theme swells toward the great river
                [00:57.75]Still flowing — the journey has just begun
            """.trimIndent()
        )
    )
}
