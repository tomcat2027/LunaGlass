package com.auramusic.tv.core.data.scanner

import com.auramusic.tv.core.audio.model.SourceType
import com.auramusic.tv.core.data.db.SourceEntity

/**
 * User-friendly address normalizer so users can enter bare LAN addresses like
 * `192.168.5.145:14533`, `nas.local:5005`, or `smb://192.168.5.10/music`
 * without ever having to type `http://` or `https://`.
 */
object SourceUrlNormalizer {

    fun normalize(source: SourceEntity): SourceEntity {
        val type = runCatching { SourceType.valueOf(source.type.uppercase()) }.getOrNull()
        return when (type) {
            SourceType.SUBSONIC -> normalizeSubsonic(source)
            SourceType.WEBDAV -> normalizeWebDav(source)
            SourceType.SMB -> normalizeSmb(source)
            else -> source.copy(host = source.host.trim())
        }
    }

    fun normalizeHttpBase(rawHost: String, defaultHttpsPorts: Set<Int> = setOf(443)): String {
        var cleaned = rawHost.trim()
        if (cleaned.isEmpty()) return ""

        // Strip accidental full-width colons or whitespace from mobile keyboards
        cleaned = cleaned.replace("：", ":").replace(" ", "")

        val hasScheme = cleaned.startsWith("http://", ignoreCase = true) ||
            cleaned.startsWith("https://", ignoreCase = true)

        if (!hasScheme) {
            val portMatch = Regex(""":(\d+)(?:/|$)""").find(cleaned)
            val port = portMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
            val scheme = if (port != null && port in defaultHttpsPorts) "https://" else "http://"
            cleaned = "$scheme$cleaned"
        }
        return cleaned.trimEnd('/')
    }

    private fun normalizeSubsonic(source: SourceEntity): SourceEntity {
        var base = normalizeHttpBase(source.host, defaultHttpsPorts = setOf(443))
        // Strip Navidrome / Subsonic web UI + REST suffixes if pasted from a browser address bar,
        // e.g. `192.168.5.145:14533/app/#/album` or `192.168.5.145:14533/rest/ping.view`.
        base = base
            .substringBefore('?')
            .substringBefore("/app/#")
            .substringBefore("/app#")
            .substringBefore("/#")
            .substringBefore("/rest/")
            .trimEnd('/')
        if (base.endsWith("/app")) base = base.removeSuffix("/app").trimEnd('/')
        if (base.endsWith("/rest")) base = base.removeSuffix("/rest").trimEnd('/')
        return source.copy(
            host = base,
            username = source.username.trim(),
            name = source.name.trim().ifBlank { "Navidrome / Subsonic" }
        )
    }

    private fun normalizeWebDav(source: SourceEntity): SourceEntity {
        val base = normalizeHttpBase(source.host, defaultHttpsPorts = setOf(443, 5006))
        return source.copy(
            host = base,
            shareOrRootPath = source.shareOrRootPath.trim(),
            username = source.username.trim(),
            name = source.name.trim().ifBlank { "WebDAV 曲库" }
        )
    }

    private fun normalizeSmb(source: SourceEntity): SourceEntity {
        var cleaned = source.host.trim()
            .replace("：", ":")
            .removePrefix("smb://")
            .removePrefix("SMB://")
            .replace("\\", "/")
            .trimStart('/')

        var hostPart = cleaned
        var sharePart = source.shareOrRootPath.trim().replace("\\", "/").trimStart('/')
        var port = source.port

        // If user pasted `192.168.5.10/music/FLAC` into host field, split host & share cleanly
        if ('/' in hostPart) {
            val idx = hostPart.indexOf('/')
            val extractedShare = hostPart.substring(idx + 1).trimStart('/')
            hostPart = hostPart.substring(0, idx)
            if (sharePart.isBlank()) sharePart = extractedShare
        }

        // If user typed `192.168.5.10:445`, split host & port
        if (':' in hostPart) {
            val parts = hostPart.split(':', limit = 2)
            hostPart = parts[0]
            if (port == null) port = parts[1].toIntOrNull()
        }

        return source.copy(
            host = hostPart.trim(),
            port = port,
            shareOrRootPath = sharePart,
            username = source.username.trim(),
            domain = source.domain.trim(),
            name = source.name.trim().ifBlank { "SMB 共享" }
        )
    }

    /**
     * When user did not explicitly specify http:// or https://, returns both http and https
     * candidates so testConnection can seamlessly fall back to HTTPS if needed.
     */
    fun httpFallbackCandidates(rawHost: String, normalizedHost: String): List<String> {
        val explicitScheme = rawHost.trim().startsWith("http://", ignoreCase = true) ||
            rawHost.trim().startsWith("https://", ignoreCase = true)
        if (explicitScheme || normalizedHost.isBlank()) return listOf(normalizedHost)
        val alt = if (normalizedHost.startsWith("http://")) {
            normalizedHost.replaceFirst("http://", "https://")
        } else {
            normalizedHost.replaceFirst("https://", "http://")
        }
        return listOf(normalizedHost, alt)
    }
}
