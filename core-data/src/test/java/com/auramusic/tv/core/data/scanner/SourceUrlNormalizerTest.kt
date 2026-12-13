package com.auramusic.tv.core.data.scanner

import com.auramusic.tv.core.data.db.SourceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [SourceUrlNormalizer] — the friendly "type an IP, never `http://`" layer used by
 * the phone PWA and the TV settings screen. All cases run on the JVM (no Android APIs).
 */
class SourceUrlNormalizerTest {

    private fun source(
        type: String,
        host: String,
        port: Int? = null,
        shareOrRootPath: String = "",
        name: String = "",
        username: String = ""
    ) = SourceEntity(
        id = "test-source",
        name = name,
        type = type,
        host = host,
        port = port,
        shareOrRootPath = shareOrRootPath,
        username = username
    )

    // region bare IP:port -> http://

    @Test
    fun `bare ip and port gains http scheme`() {
        assertEquals(
            "http://192.168.5.145:14533",
            SourceUrlNormalizer.normalizeHttpBase("192.168.5.145:14533")
        )
    }

    @Test
    fun `bare ip and port is normalized through subsonic source`() {
        val normalized = SourceUrlNormalizer.normalize(
            source(type = "SUBSONIC", host = "192.168.5.145:14533")
        )
        assertEquals("http://192.168.5.145:14533", normalized.host)
        assertEquals("Navidrome / Subsonic", normalized.name)
    }

    @Test
    fun `explicit scheme is preserved and trailing slash dropped`() {
        assertEquals(
            "https://music.example.lan:4533",
            SourceUrlNormalizer.normalizeHttpBase("https://music.example.lan:4533/")
        )
        assertEquals(
            "http://192.168.1.20:4533/library",
            SourceUrlNormalizer.normalizeHttpBase("http://192.168.1.20:4533/library/")
        )
    }

    // endregion

    // region browser suffix stripping

    @Test
    fun `navidrome app hash route suffix is stripped`() {
        val normalized = SourceUrlNormalizer.normalize(
            source(type = "SUBSONIC", host = "192.168.5.145:14533/app/#/album")
        )
        assertEquals("http://192.168.5.145:14533", normalized.host)
    }

    @Test
    fun `subsonic rest ping suffix is stripped`() {
        val normalized = SourceUrlNormalizer.normalize(
            source(type = "SUBSONIC", host = "192.168.5.145:14533/rest/ping.view")
        )
        assertEquals("http://192.168.5.145:14533", normalized.host)
    }

    @Test
    fun `plain hash route and rest endpoint are stripped`() {
        assertEquals(
            "http://192.168.5.145:14533",
            SourceUrlNormalizer.normalize(
                source(type = "SUBSONIC", host = "192.168.5.145:14533/#/albums")
            ).host
        )
        assertEquals(
            "http://192.168.5.145:14533",
            SourceUrlNormalizer.normalize(
                source(type = "SUBSONIC", host = "http://192.168.5.145:14533/rest")
            ).host
        )
    }

    @Test
    fun `query string on pasted subsonic url is stripped`() {
        assertEquals(
            "http://192.168.5.145:14533",
            SourceUrlNormalizer.normalize(
                source(type = "SUBSONIC", host = "192.168.5.145:14533/?u=admin")
            ).host
        )
    }

    // endregion

    // region https defaults for secure ports

    @Test
    fun `port 443 defaults to https`() {
        val normalized = SourceUrlNormalizer.normalize(
            source(type = "SUBSONIC", host = "192.168.5.145:443")
        )
        assertEquals("https://192.168.5.145:443", normalized.host)
    }

    @Test
    fun `port 5006 webdav defaults to https`() {
        val normalized = SourceUrlNormalizer.normalize(
            source(type = "WEBDAV", host = "192.168.5.10:5006", shareOrRootPath = "/dav/music")
        )
        assertEquals("https://192.168.5.10:5006", normalized.host)
    }

    @Test
    fun `webdav plain port keeps http and trims root path`() {
        val normalized = SourceUrlNormalizer.normalize(
            source(type = "WEBDAV", host = "192.168.5.10:5005", shareOrRootPath = "  /dav/music  ")
        )
        assertEquals("http://192.168.5.10:5005", normalized.host)
        assertEquals("/dav/music", normalized.shareOrRootPath)
    }

    // endregion

    // region SMB share parsing

    @Test
    fun `smb scheme url splits host and share`() {
        val normalized = SourceUrlNormalizer.normalize(
            source(type = "SMB", host = "smb://192.168.5.10/music")
        )
        assertEquals("192.168.5.10", normalized.host)
        assertEquals("music", normalized.shareOrRootPath)
    }

    @Test
    fun `windows unc path splits host and share`() {
        val normalized = SourceUrlNormalizer.normalize(
            source(type = "SMB", host = "\\\\192.168.5.10\\music")
        )
        assertEquals("192.168.5.10", normalized.host)
        assertEquals("music", normalized.shareOrRootPath)
    }

    @Test
    fun `bare smb host with slash splits host and share`() {
        val normalized = SourceUrlNormalizer.normalize(
            source(type = "SMB", host = "192.168.5.10/music")
        )
        assertEquals("192.168.5.10", normalized.host)
        assertEquals("music", normalized.shareOrRootPath)
    }

    @Test
    fun `smb host port and share are all parsed`() {
        val normalized = SourceUrlNormalizer.normalize(
            source(type = "SMB", host = "smb://192.168.5.10:1445/music/FLAC")
        )
        assertEquals("192.168.5.10", normalized.host)
        assertEquals(1445, normalized.port)
        assertEquals("music/FLAC", normalized.shareOrRootPath)
    }

    @Test
    fun `explicit smb share wins over host suffix`() {
        val normalized = SourceUrlNormalizer.normalize(
            source(type = "SMB", host = "smb://192.168.5.10", shareOrRootPath = "\\media\\Music")
        )
        assertEquals("192.168.5.10", normalized.host)
        assertEquals("media/Music", normalized.shareOrRootPath)
        assertNull(normalized.port)
    }

    // endregion

    // region connectivity fallback candidates

    @Test
    fun `bare address yields http then https candidates`() {
        val normalized = SourceUrlNormalizer.normalize(
            source(type = "SUBSONIC", host = "192.168.5.145:14533")
        )
        val candidates = SourceUrlNormalizer.httpFallbackCandidates(
            rawHost = "192.168.5.145:14533",
            normalizedHost = normalized.host
        )
        assertEquals(
            listOf("http://192.168.5.145:14533", "https://192.168.5.145:14533"),
            candidates
        )
    }

    @Test
    fun `explicit scheme does not add a fallback candidate`() {
        val candidates = SourceUrlNormalizer.httpFallbackCandidates(
            rawHost = "https://192.168.5.145:14533",
            normalizedHost = "https://192.168.5.145:14533"
        )
        assertEquals(listOf("https://192.168.5.145:14533"), candidates)
    }

    @Test
    fun `blank host is handled without crashing`() {
        assertEquals("", SourceUrlNormalizer.normalizeHttpBase("   "))
        val candidates = SourceUrlNormalizer.httpFallbackCandidates("", "")
        assertTrue(candidates.isEmpty() || candidates == listOf(""))
    }

    // endregion
}
