package work.lclpnet.gaco.asset.cache

import java.net.http.HttpHeaders
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Caching-relevant information of an HTTP response (see RFC 9111).
 */
public data class CacheControl(
    val maxAge: Duration? = null,
    val noStore: Boolean = false,
    val noCache: Boolean = false,
    val etag: String? = null,
    val lastModified: String? = null,
) {

    /** The max age to apply to a cache entry, `null` uses the cache's default. */
    val effectiveMaxAge: Duration?
        get() = if (noCache) Duration.ZERO else maxAge

    public companion object {

        public fun fromHeaders(headers: HttpHeaders): CacheControl = parse(
            cacheControl = headers.allValues("Cache-Control").joinToString(",").ifEmpty { null },
            etag = headers.firstValue("ETag").orElse(null),
            lastModified = headers.firstValue("Last-Modified").orElse(null),
        )

        public fun parse(cacheControl: String?, etag: String? = null, lastModified: String? = null): CacheControl {
            var maxAge: Duration? = null
            var noStore = false
            var noCache = false

            cacheControl?.split(',')?.forEach { directive ->
                val parts = directive.trim().split('=', limit = 2)
                val name = parts[0].trim().lowercase()
                val value = parts.getOrNull(1)?.trim()?.removeSurrounding("\"")

                when (name) {
                    "max-age" -> value?.toLongOrNull()?.takeIf { it >= 0 }?.let { maxAge = it.seconds }
                    "no-store" -> noStore = true
                    "no-cache" -> noCache = true
                }
            }

            return CacheControl(
                maxAge = maxAge,
                noStore = noStore,
                noCache = noCache,
                etag = etag?.trim()?.ifEmpty { null },
                lastModified = lastModified?.trim()?.ifEmpty { null },
            )
        }
    }
}
