package com.auramusic.tv.core.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Pure-JVM tests for the update manifest/verification logic in [AppUpdateManager]'s file:
 * [UpdateManifest] resolution helpers and [UpdateVerification]. The Android-dependent
 * check/download/installer paths need a Context/PackageManager and are not covered here.
 */
class AppUpdateManagerTest {

    @Test
    fun `mandatory prompts and their retry errors survive dismissal`() {
        val update = manifest(forceUpdate = true)
        val forced = UpdateUiState.Available(update, isForced = true)
        val retry = UpdateUiState.Error("download failed", update)
        assertEquals(forced, forced.afterDismiss())
        assertEquals(retry, retry.afterDismiss())
        assertEquals(UpdateUiState.Idle, UpdateUiState.Available(manifest()).afterDismiss())
        assertEquals(UpdateUiState.Idle, UpdateUiState.Error("check failed").afterDismiss())
    }

    @get:Rule
    val temp = TemporaryFolder()

    private fun manifest(
        versionCode: Int = 10,
        versionName: String = "1.0.10",
        packageName: String = "",
        minSdk: Int = 26,
        minSupportedCode: Int = 0,
        forceUpdate: Boolean = false,
        fileSize: Long = 0L,
        sizeBytes: Long = 0L,
        sha256: String = "",
        apkUrls: List<String> = emptyList(),
        apkUrl: String = "",
        downloadUrl: String = "",
        changelog: List<String> = emptyList(),
        releaseNotes: String = ""
    ) = UpdateManifest(
        packageName = packageName,
        versionCode = versionCode,
        versionName = versionName,
        minSdk = minSdk,
        minSupportedCode = minSupportedCode,
        forceUpdate = forceUpdate,
        fileSize = fileSize,
        sizeBytes = sizeBytes,
        sha256 = sha256,
        apkUrls = apkUrls,
        apkUrl = apkUrl,
        downloadUrl = downloadUrl,
        changelog = changelog,
        releaseNotes = releaseNotes
    )

    // region manifest helpers

    @Test
    fun `resolvedApkUrls merges mirrors trims and deduplicates`() {
        val manifest = manifest(
            apkUrls = listOf(
                " https://mirror1/a.apk ",
                "https://mirror2/b.apk",
                "ftp://bad/c.apk",
                "",
                "https://mirror1/a.apk"
            ),
            apkUrl = "  https://mirror3/c.apk  ",
            downloadUrl = "http://mirror4/d.apk"
        )

        assertEquals(
            listOf(
                "https://mirror1/a.apk",
                "https://mirror2/b.apk",
                "https://mirror3/c.apk",
                "http://mirror4/d.apk"
            ),
            manifest.resolvedApkUrls()
        )
    }

    @Test
    fun `resolvedApkUrls accepts uppercase schemes but rejects lookalike prefixes`() {
        val uppercase = manifest(
            apkUrls = listOf("HTTP://UPPER/a.apk"),
            apkUrl = "HTTPS://UPPER/b.apk"
        )
        assertEquals(
            listOf("HTTP://UPPER/a.apk", "HTTPS://UPPER/b.apk"),
            uppercase.resolvedApkUrls()
        )

        val lookalikes = manifest(
            apkUrls = listOf("httpfoo", "httpsx://host/a.apk", "httpx://host/b.apk"),
            apkUrl = "http-not-a-url",
            downloadUrl = "https://"
        )
        assertEquals(listOf("https://"), lookalikes.resolvedApkUrls())
    }

    @Test
    fun `resolvedFileSize prefers fileSize then sizeBytes`() {
        assertEquals(10L, manifest(fileSize = 10L, sizeBytes = 20L).resolvedFileSize())
        assertEquals(20L, manifest(fileSize = 0L, sizeBytes = 20L).resolvedFileSize())
        assertEquals(20L, manifest(fileSize = -5L, sizeBytes = 20L).resolvedFileSize())
        assertEquals(0L, manifest(fileSize = 0L, sizeBytes = -1L).resolvedFileSize())
    }

    @Test
    fun `resolvedChangelog uses release notes lines when changelog is empty`() {
        assertEquals(
            listOf("a", "b"),
            manifest(changelog = listOf("a", "b"), releaseNotes = "x\ny").resolvedChangelog()
        )
        assertEquals(
            listOf("line1", "line2"),
            manifest(releaseNotes = "  line1 \n\n line2\n").resolvedChangelog()
        )
        assertTrue(manifest(releaseNotes = " \n \n").resolvedChangelog().isEmpty())
    }

    // endregion

    // region parseManifest

    @Test
    fun `parseManifest accepts the static latest json shape`() {
        val parsed = UpdateVerification.parseManifest(
            """
            {
              "packageName": "com.auramusic.tv",
              "versionCode": 121,
              "versionName": "1.1.7",
              "minSdk": 26,
              "fileSize": 12345678,
              "sha256": "ABCDEF",
              "apkUrls": [" https://mirror1/a.apk ", "ftp://bad/a.apk"],
              "apkUrl": "https://mirror2/b.apk",
              "changelog": ["Fix A", "Fix B"],
              "unknown": {"x": 1}
            }
            """.trimIndent()
        ).getOrThrow()

        assertEquals("com.auramusic.tv", parsed.packageName)
        assertEquals(121, parsed.versionCode)
        assertEquals("1.1.7", parsed.versionName)
        assertEquals(26, parsed.minSdk)
        assertEquals(12345678L, parsed.resolvedFileSize())
        assertEquals("ABCDEF", parsed.sha256)
        assertEquals(
            listOf("https://mirror1/a.apk", "https://mirror2/b.apk"),
            parsed.resolvedApkUrls()
        )
        assertEquals(listOf("Fix A", "Fix B"), parsed.resolvedChangelog())
    }

    @Test
    fun `parseManifest accepts the HomeTV update api shape`() {
        val parsed = UpdateVerification.parseManifest(
            """
            {
              "versionCode": 7,
              "versionName": "1.0.7",
              "sizeBytes": 999,
              "downloadUrl": "https://dl.example/x.apk",
              "releaseNotes": "line1\n\n line2 ",
              "minSupportedCode": 5,
              "forceUpdate": true
            }
            """.trimIndent()
        ).getOrThrow()

        assertEquals(listOf("https://dl.example/x.apk"), parsed.resolvedApkUrls())
        assertEquals(999L, parsed.resolvedFileSize())
        assertEquals(listOf("line1", "line2"), parsed.resolvedChangelog())
        assertEquals(5, parsed.minSupportedCode)
        assertTrue(parsed.forceUpdate)
        assertEquals(26, parsed.minSdk)
    }

    @Test
    fun `parseManifest coerces explicit nulls for optional fields`() {
        val parsed = UpdateVerification.parseManifest(
            """
            {
              "versionCode": 5,
              "versionName": "1.0.5",
              "packageName": null,
              "minSdk": null,
              "minSupportedCode": null,
              "forceUpdate": null,
              "fileSize": null,
              "sizeBytes": null,
              "sha256": null,
              "apkUrls": null,
              "apkUrl": null,
              "downloadUrl": "https://dl.example/a.apk",
              "changelog": null,
              "releaseNotes": null
            }
            """.trimIndent()
        ).getOrThrow()

        assertEquals("", parsed.packageName)
        assertEquals(26, parsed.minSdk)
        assertEquals(0, parsed.minSupportedCode)
        assertFalse(parsed.forceUpdate)
        assertEquals(0L, parsed.resolvedFileSize())
        assertEquals("", parsed.sha256)
        assertEquals(listOf("https://dl.example/a.apk"), parsed.resolvedApkUrls())
        assertTrue(parsed.resolvedChangelog().isEmpty())
    }

    @Test
    fun `parseManifest rejects malformed html and incomplete payloads`() {
        val html = UpdateVerification.parseManifest("<!DOCTYPE html><html><body>login</body></html>")
        assertTrue(html.isFailure)
        assertTrue(html.exceptionOrNull()!!.message!!.contains("HTML"))

        assertTrue(UpdateVerification.parseManifest("").isFailure)
        assertTrue(UpdateVerification.parseManifest("[]").isFailure)
        assertTrue(UpdateVerification.parseManifest("{not json").isFailure)
        assertTrue(UpdateVerification.parseManifest("""{"versionName":"1.0"}""").isFailure)
        assertTrue(
            UpdateVerification.parseManifest("""{"versionCode":null,"versionName":"1.0"}""").isFailure
        )
    }

    // endregion

    // region compatibility

    @Test
    fun `isCompatibleNewerVersion enforces version package sdk and url`() {
        val valid = manifest(
            versionCode = 10,
            packageName = "com.auramusic.tv",
            minSdk = 26,
            apkUrl = "https://dl.example/a.apk"
        )

        assertTrue(UpdateVerification.isCompatibleNewerVersion("com.auramusic.tv", 9, 30, valid))
        assertFalse(UpdateVerification.isCompatibleNewerVersion("com.auramusic.tv", 10, 30, valid))
        assertFalse(UpdateVerification.isCompatibleNewerVersion("com.auramusic.tv", 11, 30, valid))
        assertFalse(UpdateVerification.isCompatibleNewerVersion("com.other", 9, 30, valid))
        assertTrue(
            UpdateVerification.isCompatibleNewerVersion(
                "com.auramusic.tv", 9, 30, valid.copy(packageName = "  ")
            )
        )
        assertTrue(
            UpdateVerification.isCompatibleNewerVersion(
                "com.auramusic.tv", 9, 30, valid.copy(packageName = " com.auramusic.tv ")
            )
        )
        assertFalse(
            UpdateVerification.isCompatibleNewerVersion(
                "com.auramusic.tv", 9, 30, valid.copy(minSdk = 31)
            )
        )
        assertTrue(
            UpdateVerification.isCompatibleNewerVersion(
                "com.auramusic.tv", 9, 30, valid.copy(minSdk = 30)
            )
        )
        assertTrue(
            UpdateVerification.isCompatibleNewerVersion(
                "com.auramusic.tv", 9, 0, valid.copy(minSdk = 0)
            )
        )
    }

    @Test
    fun `isCompatibleNewerVersion requires a real downloadable url`() {
        val base = manifest(versionCode = 10, apkUrl = "https://dl.example/a.apk")

        assertFalse(
            UpdateVerification.isCompatibleNewerVersion(
                "com.auramusic.tv", 9, 30,
                base.copy(apkUrl = "", apkUrls = listOf("ftp://x/a.apk", "not-a-url"))
            )
        )
        assertTrue(
            UpdateVerification.isCompatibleNewerVersion(
                "com.auramusic.tv", 9, 30, base.copy(apkUrl = "", downloadUrl = "http://dl/a.apk")
            )
        )
        assertFalse(
            UpdateVerification.isCompatibleNewerVersion(
                "com.auramusic.tv", 9, 30, base.copy(apkUrl = "httpfoo")
            )
        )
        assertTrue(
            UpdateVerification.isCompatibleNewerVersion(
                "com.auramusic.tv", 9, 30, base.copy(apkUrl = "HTTP://UPPER/a.apk")
            )
        )
    }

    @Test
    fun `isCompatibleNewerVersion handles Int version boundaries`() {
        val highest = manifest(versionCode = Int.MAX_VALUE, apkUrl = "https://dl.example/a.apk")

        assertTrue(
            UpdateVerification.isCompatibleNewerVersion(
                "com.auramusic.tv", Int.MAX_VALUE - 1, 30, highest
            )
        )
        assertFalse(
            UpdateVerification.isCompatibleNewerVersion(
                "com.auramusic.tv", Int.MAX_VALUE, 30, highest
            )
        )
        assertFalse(
            UpdateVerification.isCompatibleNewerVersion(
                "com.auramusic.tv", 0, 30, manifest(versionCode = 0, apkUrl = "https://dl.example/a.apk")
            )
        )
    }

    @Test
    fun `isForceUpdateRequired honours forceUpdate and minSupportedCode boundaries`() {
        val forced = manifest(versionCode = 20, forceUpdate = true, apkUrl = "https://dl.example/a.apk")
        assertTrue(UpdateVerification.isForceUpdateRequired(19, forced))
        assertTrue(UpdateVerification.isForceUpdateRequired(0, forced))
        assertFalse(UpdateVerification.isForceUpdateRequired(20, forced))
        assertFalse(UpdateVerification.isForceUpdateRequired(21, forced))

        val minSupported = manifest(
            versionCode = 20,
            minSupportedCode = 15,
            apkUrl = "https://dl.example/a.apk"
        )
        assertTrue(UpdateVerification.isForceUpdateRequired(14, minSupported))
        assertFalse(UpdateVerification.isForceUpdateRequired(15, minSupported))
        assertFalse(UpdateVerification.isForceUpdateRequired(19, minSupported))
        assertFalse(UpdateVerification.isForceUpdateRequired(20, minSupported))

        // minSupportedCode <= 0 disables the floor; forceUpdate=false never forces.
        assertFalse(UpdateVerification.isForceUpdateRequired(19, minSupported.copy(minSupportedCode = 0)))
        assertFalse(UpdateVerification.isForceUpdateRequired(19, minSupported.copy(minSupportedCode = -5)))
        assertFalse(UpdateVerification.isForceUpdateRequired(19, minSupported.copy(forceUpdate = false)))
        assertTrue(UpdateVerification.isForceUpdateRequired(19, minSupported.copy(forceUpdate = true)))

        // A force flag/minSupported floor never forces installing an equal or older build.
        assertFalse(UpdateVerification.isForceUpdateRequired(20, forced.copy(versionCode = 20)))
        assertFalse(UpdateVerification.isForceUpdateRequired(21, forced.copy(versionCode = 20)))
        assertFalse(
            UpdateVerification.isForceUpdateRequired(
                100, manifest(versionCode = 90, minSupportedCode = 95, forceUpdate = true)
            )
        )

        // Integer boundary versions.
        val highest = manifest(
            versionCode = Int.MAX_VALUE,
            minSupportedCode = Int.MAX_VALUE,
            apkUrl = "https://dl.example/a.apk"
        )
        assertTrue(UpdateVerification.isForceUpdateRequired(Int.MAX_VALUE - 1, highest))
        assertFalse(UpdateVerification.isForceUpdateRequired(Int.MAX_VALUE, highest))
        assertFalse(UpdateVerification.isForceUpdateRequired(Int.MIN_VALUE, highest.copy(versionCode = Int.MIN_VALUE)))
    }

    @Test
    fun `isForceUpdateRequired combines with compatibility checks`() {
        val mandatory = manifest(
            versionCode = 10,
            minSupportedCode = 8,
            forceUpdate = true,
            packageName = "com.auramusic.tv",
            minSdk = 26,
            apkUrl = "https://dl.example/a.apk"
        )
        assertTrue(UpdateVerification.isCompatibleNewerVersion("com.auramusic.tv", 7, 30, mandatory))
        assertTrue(UpdateVerification.isForceUpdateRequired(7, mandatory))
        assertFalse(UpdateVerification.isForceUpdateRequired(10, mandatory))

        val incompatible = mandatory.copy(minSdk = 40)
        assertFalse(UpdateVerification.isCompatibleNewerVersion("com.auramusic.tv", 7, 30, incompatible))
    }

    // endregion

    // region content type / hash / urls

    @Test
    fun `isLikelyHtmlContentType matches html media types only`() {
        assertFalse(UpdateVerification.isLikelyHtmlContentType(null))
        assertFalse(UpdateVerification.isLikelyHtmlContentType(""))
        assertFalse(UpdateVerification.isLikelyHtmlContentType("   "))
        assertTrue(UpdateVerification.isLikelyHtmlContentType("text/html"))
        assertTrue(UpdateVerification.isLikelyHtmlContentType("TEXT/HTML; charset=UTF-8"))
        assertFalse(UpdateVerification.isLikelyHtmlContentType("application/json"))
        assertFalse(UpdateVerification.isLikelyHtmlContentType("application/xhtml+xml"))
    }

    @Test
    fun `sha256 helpers match known vectors and stream large files`() {
        val abcHash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        val emptyHash = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

        assertEquals(abcHash, UpdateVerification.sha256BytesHex("abc".toByteArray()))
        assertEquals(emptyHash, UpdateVerification.sha256BytesHex(ByteArray(0)))

        val abcFile = temp.newFile("abc.bin").apply { writeBytes("abc".toByteArray()) }
        assertEquals(abcHash, UpdateVerification.sha256Hex(abcFile))

        val emptyFile = temp.newFile("empty.bin")
        assertEquals(emptyHash, UpdateVerification.sha256Hex(emptyFile))

        // Larger than the 16KB read buffer to exercise multiple digest chunks.
        val big = ByteArray(40_000) { (it % 251).toByte() }
        val bigFile = temp.newFile("big.bin").apply { writeBytes(big) }
        assertEquals(UpdateVerification.sha256BytesHex(big), UpdateVerification.sha256Hex(bigFile))
    }

    @Test
    fun `verifySha256 is case and whitespace insensitive and optional when expected is empty`() {
        val hash = "BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD"

        assertTrue(UpdateVerification.verifySha256(hash, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"))
        assertTrue(UpdateVerification.verifySha256("  $hash  ", "  ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad  "))
        assertFalse(UpdateVerification.verifySha256(hash, "ba7816bf"))
        assertTrue(UpdateVerification.verifySha256("anything", ""))
        assertTrue(UpdateVerification.verifySha256("anything", "   "))
    }

    @Test
    fun `splitUrls splits on separators trims filters and keeps order`() {
        assertEquals(
            listOf("https://a", "http://b", "HTTP://C", "https://d"),
            UpdateVerification.splitUrls(
                "https://a, http://b\nhttps://a; ftp://x, not-a-url; HTTP://C \r\n https://d;;"
            )
        )
        assertTrue(UpdateVerification.splitUrls("").isEmpty())
        assertTrue(UpdateVerification.splitUrls(" , ; \n ").isEmpty())
        assertEquals(
            listOf("https://a", "https://b"),
            UpdateVerification.splitUrls("https://a,https://a,https://b")
        )
    }

    // endregion
}
