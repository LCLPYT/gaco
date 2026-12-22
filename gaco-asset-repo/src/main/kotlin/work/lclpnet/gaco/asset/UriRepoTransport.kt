package work.lclpnet.gaco.asset

import org.slf4j.Logger
import work.lclpnet.gaco.asset.cache.CacheControl
import work.lclpnet.gaco.asset.cache.CacheMetadata
import work.lclpnet.gaco.asset.cache.RepoCache
import work.lclpnet.gaco.asset.cache.RepoCacheEntry
import work.lclpnet.gaco.asset.cache.RepoCacheStoreResult
import work.lclpnet.gaco.asset.config.RepositoryAuth
import work.lclpnet.gaco.asset.internal.acquireOnIo
import work.lclpnet.gaco.asset.internal.encodeRepoPath
import work.lclpnet.gaco.asset.internal.releaseQuietly
import work.lclpnet.gaco.asset.internal.repoPathError
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.util.*
import kotlin.io.path.inputStream
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

/**
 * A [RepoTransport] for `file:` and `http(s):` URIs.
 *
 * @param cache Cache for `http(s):` responses, or `null` to disable caching. Ignored for `file:` roots.
 * @param auth Credentials sent with HTTP requests to the origin of [root].
 * @throws IllegalArgumentException If the uri scheme is not supported, or if [auth] is set for a plain `http:` root that is not a loopback address, or if the auth header is invalid.
 */
public class UriRepoTransport @JvmOverloads constructor(
    root: URI,
    private val logger: Logger,
    public val cache: RepoCache? = null,
    auth: RepositoryAuth? = null,
) : RepoTransport {

    init {
        // validated before anything else, so that only hierarchical file and http(s) URIs are handled below
        require(root.scheme?.lowercase() in SUPPORTED_SCHEMES && !root.isOpaque) {
            "Unsupported repository uri scheme '${root.scheme}', supported are: ${SUPPORTED_SCHEMES.joinToString()}"
        }
    }

    public val root: URI = if (root.rawPath.endsWith("/")) {
        root
    } else {
        root.resolve(root.rawPath + "/")
    }

    /** The auth header (name to value) */
    private val authHeader: Pair<String, String>? = auth?.let(::authHeader)

    init {
        if (authHeader != null) {
            when (this.root.scheme?.lowercase()) {
                "https" -> validateAuthHeader(authHeader)

                "http" -> {
                    require(isLoopback(this.root.host)) {
                        "Auth is only allowed for https repositories, or http on localhost: ${this.root.redacted}"
                    }

                    validateAuthHeader(authHeader)
                }

                else -> logger.warn("{} has auth configured, which is ignored for local repositories", this)
            }
        }
    }

    private val clientLock = Any()
    private var client: HttpClient? = null
    private var closed = false

    /**
     * @throws IllegalArgumentException If [path] is not a valid repository path, see [work.lclpnet.gaco.asset.internal.repoPathError].
     * @throws IllegalStateException If this transport is closed.
     */
    override suspend fun getFile(path: String): InputStream? {
        logger.debug("{}::getFile {}", this, path)

        synchronized(clientLock) {
            check(!closed) { "$this is closed" }
        }

        repoPathError(path)?.let {
          throw IllegalArgumentException(it) 
        }

        val uri = root.resolve(encodeRepoPath(path))

        return openStream(path, uri)
    }

    /**
     * Close this transport. Subsequent calls to [getFile] fail.
     *
     * The HTTP client is shut down gracefully: no new requests are accepted, but streams that were already returned
     * by [getFile] remain readable.
     */
    override fun close() {
        val client = synchronized(clientLock) {
            closed = true
            client.also { this.client = null }
        }

        client?.shutdown()
    }

    override fun toString(): String {
        return "UriRepoTransport{root=${root.redacted}}"
    }

    private fun httpClient(): HttpClient = synchronized(clientLock) {
        check(!closed) { "$this is closed" }

        client ?: HttpClient.newBuilder()
            .connectTimeout(10.seconds.toJavaDuration())
            // redirects are followed manually, so that credentials are not sent to other origins
            .followRedirects(HttpClient.Redirect.NEVER)
            .build()
            .also { client = it }
    }

    /** Validate the header name and value by trying java.net.http */
    private fun validateAuthHeader(header: Pair<String, String>) {
        try {
            HttpRequest.newBuilder(root).header(header.first, header.second)
        } catch (_: IllegalArgumentException) {
            // the original message may contain a secret value
            throw IllegalArgumentException("Invalid auth header '${header.first}' for ${root.redacted}")
        }
    }

    private suspend fun openStream(path: String, uri: URI): InputStream? = when (uri.scheme?.lowercase()) {
        "file" -> try {
            acquireOnIo {
                Path.of(uri).inputStream()
            }
        } catch (_: NoSuchFileException) {
            null
        }

        "http", "https" -> {
            openHttp(path, uri)
        }

        else -> throw IllegalStateException("Unsupported uri scheme: ${uri.scheme}")
    }

    private suspend fun openHttp(path: String, uri: URI): InputStream? {
        logger.debug("{}::openHttp - {}", this, uri.redacted)

        val cache = cache ?: return fetchUncached(uri)

        val entry = cache.lookup(path)

        if (entry != null && entry.fresh) {
            logger.debug("{}::openHttp CACHE HIT - {}", this, uri.redacted)
            return entry.open()
        }

        logger.debug("{}::openHttp CACHE {} - {}", this, if (entry == null) "MISS" else "STALE", uri.redacted)

        val response = try {
            send(uri, entry?.metadata)
        } catch (e: IOException) {
            if (entry == null) throw e

            logger.warn("{}::openHttp failed to fetch {}, serving stale cache entry", this, uri.redacted, e)
            return entry.open()
        }

        // the body is closed if handling fails at any point (closing it again is a no-op)
        return response.closingBodyOnFailure {
            handleResponse(path, uri, response, cache, entry)
        }
    }

    /**
     * Handle the response of a (possibly conditional) request for a cached transport.
     * The response body is either closed or handed off before returning.
     */
    private suspend fun handleResponse(
        path: String,
        uri: URI,
        response: HttpResponse<InputStream>,
        cache: RepoCache,
        entry: RepoCacheEntry?,
    ): InputStream? {
        val status = response.statusCode()

        return when {
            status == 304 && entry != null -> {
                response.closeBody()
                logger.debug("{}::openHttp NOT MODIFIED - {}", this, uri.redacted)
                cache.refresh(entry, CacheControl.fromHeaders(response.headers())).open()
            }

            status in 200..299 -> {
                val cacheControl = CacheControl.fromHeaders(response.headers())

                if (cacheControl.noStore) {
                    cache.remove(path)
                    return response.body()
                }

                // the cache takes ownership of the body
                when (val result = cache.store(path, response.body(), cacheControl)) {
                    is RepoCacheStoreResult.Success -> result.entry.open()

                    is RepoCacheStoreResult.Error -> {
                        // the response body was consumed by the failed store, so it has to be fetched again
                        logger.warn("{}::openHttp failed to cache {}, fetching uncached", this, uri.redacted, result.error)
                        fetchUncached(uri)
                    }
                }
            }

            status == 404 -> {
                response.closeBody()
                cache.remove(path)
                null
            }

            status >= 500 && entry != null -> {
                response.closeBody()
                logger.warn("{}::openHttp HTTP {} for {}, serving stale cache entry", this, status, uri.redacted)
                entry.open()
            }

            else -> {
                response.closeBody()
                throw IOException("HTTP $status for ${uri.redacted}")
            }
        }
    }

    private suspend fun fetchUncached(uri: URI): InputStream? {
        logger.debug("{}::openHttp FETCH - {}", this, uri.redacted)

        val response = send(uri, null)

        return when (val status = response.statusCode()) {
            in 200..299 -> response.body()

            404 -> {
                response.closeBody()
                null
            }

            else -> {
                response.closeBody()
                throw IOException("HTTP $status for ${uri.redacted}")
            }
        }
    }

    /**
     * Send a GET request, following redirects.
     * Credentials are only sent to the origin of [root].
     */
    private suspend fun send(uri: URI, validators: CacheMetadata?): HttpResponse<InputStream> {
        var current = uri
        var redirects = 0

        while (true) {
            val response = sendOnce(current, validators)

            if (response.statusCode() !in REDIRECT_CODES) return response

            val next = response.closingBodyOnFailure {
                val location = response.headers().firstValue("Location").orElse(null) ?: return response

                val next = try {
                    current.resolve(location)
                } catch (_: IllegalArgumentException) {
                    throw IOException("Invalid redirect location from ${current.redacted}")
                }

                val nextScheme = next.scheme?.lowercase()

                if (nextScheme != "http" && nextScheme != "https") {
                    throw IOException("Refusing to follow redirect from ${current.redacted} to non-HTTP location")
                }

                // never downgrade from https to http
                if (current.scheme.equals("https", ignoreCase = true) && nextScheme == "http") {
                    throw IOException("Refusing to follow redirect from ${current.redacted} to ${next.redacted} (https to http)")
                }

                if (++redirects > MAX_REDIRECTS) {
                    throw IOException("Too many redirects for ${uri.redacted}")
                }

                next
            }

            response.closeBody()
            logger.debug("{}::send REDIRECT {} -> {}", this, current.redacted, next.redacted)

            current = next
        }
    }

    private suspend fun sendOnce(uri: URI, validators: CacheMetadata?): HttpResponse<InputStream> {
        val builder = HttpRequest.newBuilder(uri)
            .timeout(30.seconds.toJavaDuration())
            .GET()

        validators?.etag?.let { builder.header("If-None-Match", it) }
        validators?.lastModified?.let { builder.header("If-Modified-Since", it) }

        if (authHeader != null && isSameOrigin(root, uri)) {
            builder.header(authHeader.first, authHeader.second)
        }

        val request = builder.build()

        val client = httpClient()

        // the body is closed if the coroutine is cancelled after the response was received
        return acquireOnIo({ it.closeBody() }) {
            client.send(request, HttpResponse.BodyHandlers.ofInputStream())
        }
    }

    /**
     * Close the response body.
     * Not suspending, so that it also runs in cancelled coroutines;
     * closing the body stream does not block.
     */
    private fun HttpResponse<InputStream>.closeBody() {
        body().close()
    }

    /** Run [block], closing the response body if it fails. */
    private inline fun <T> HttpResponse<InputStream>.closingBodyOnFailure(block: () -> T): T {
        try {
            return block()
        } catch (e: Throwable) {
            releaseQuietly(this, { it.closeBody() }, e)
            throw e
        }
    }

    private companion object {
        private const val MAX_REDIRECTS = 5
        private val SUPPORTED_SCHEMES = setOf("file", "http", "https")
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "::1", "[::1]")

        private fun authHeader(auth: RepositoryAuth): Pair<String, String> = when (auth) {
            is RepositoryAuth.Header -> auth.header to auth.value

            is RepositoryAuth.Basic -> {
                val credentials = "${auth.user}:${auth.password}".toByteArray(Charsets.UTF_8)
                "Authorization" to "Basic " + Base64.getEncoder().encodeToString(credentials)
            }
        }

        private fun isLoopback(host: String?): Boolean = host != null && host.lowercase() in LOOPBACK_HOSTS

        private fun isSameOrigin(a: URI, b: URI): Boolean {
            return a.scheme.equals(b.scheme, ignoreCase = true)
                    && a.host.equals(b.host, ignoreCase = true)
                    && effectivePort(a) == effectivePort(b)
        }

        private fun effectivePort(uri: URI): Int = when {
            uri.port != -1 -> uri.port
            uri.scheme.equals("https", ignoreCase = true) -> 443
            uri.scheme.equals("http", ignoreCase = true) -> 80
            else -> -1
        }

        /** Remove user info from a uri, so that it can be logged. */
        private val URI.redacted: String get() {
            if (rawUserInfo == null) return toString()

            return try {
                URI(scheme, null, host, port, path, query, fragment).toString()
            } catch (_: Exception) {
                "$scheme://***"
            }
        }
    }
}
