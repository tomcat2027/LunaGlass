package android.net

import android.os.Parcel

/**
 * Minimal in-memory [Uri] implementation for local JVM tests (android.net.Uri is a throwing stub
 * there). Only the accessors used by the data sources are implemented.
 */
class TestUri(
    private val raw: String,
    private val scheme: String? = null,
    private val host: String? = null,
    private val segments: List<String> = emptyList(),
    private val path: String = segments.joinToString("/", prefix = "/")
) : Uri() {
    override fun isHierarchical(): Boolean = true
    override fun isRelative(): Boolean = scheme == null
    override fun getScheme(): String? = scheme
    override fun getSchemeSpecificPart(): String = path
    override fun getEncodedSchemeSpecificPart(): String = path
    override fun getAuthority(): String? = host
    override fun getEncodedAuthority(): String? = host
    override fun getUserInfo(): String? = null
    override fun getEncodedUserInfo(): String? = null
    override fun getHost(): String? = host
    override fun getPort(): Int = -1
    override fun getPath(): String = path
    override fun getEncodedPath(): String = path
    override fun getQuery(): String? = null
    override fun getEncodedQuery(): String? = null
    override fun getFragment(): String? = null
    override fun getEncodedFragment(): String? = null
    override fun getPathSegments(): List<String> = segments
    override fun getLastPathSegment(): String? = segments.lastOrNull()
    override fun toString(): String = raw
    override fun buildUpon(): Uri.Builder = throw UnsupportedOperationException("not needed in tests")
    override fun equals(other: Any?): Boolean = other is TestUri && other.raw == raw
    override fun hashCode(): Int = raw.hashCode()
    override fun compareTo(other: Uri): Int = raw.compareTo(other.toString())
    override fun describeContents(): Int = 0
    override fun writeToParcel(dest: Parcel, flags: Int) = Unit
}
