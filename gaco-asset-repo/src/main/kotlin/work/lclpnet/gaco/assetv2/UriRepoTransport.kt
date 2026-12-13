package work.lclpnet.gaco.assetv2

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.Logger
import work.lclpnet.gaco.assetv2.cache.CacheControl
import work.lclpnet.gaco.assetv2.cache.CacheMetadata
import work.lclpnet.gaco.assetv2.cache.RepoCache
import work.lclpnet.gaco.assetv2.cache.RepoCacheStoreResult
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import kotlin.io.path.inputStream
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

class UriRepoTransport(
    root: URI,
    val logger: Logger,
    val cache: RepoCache? = null,
) : RepoTransport {

    val root: URI = if (root.path.endsWith("/")) {
        root
    } else {
        root.resolve(root.path + "/")
    }

    private val httpClient: HttpClient by lazy {
        HttpClient.newBuilder()
            .connectTimeout(10.seconds.toJavaDuration())
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build()
    }

    override suspend fun getFile(path: String): InputStream? {
        logger.info("{}::getFile {}", this, path)

        val uri = root.resolve(path)

        return openStream(path, uri)
    }

    override suspend fun getUri(path: String): URI {
        logger.debug("{}::getUri {}", this, path)

        return root.resolve(path)
    }

    override fun toString(): String {
        return "UriRepoTransport{root=$root}"
    }

    private suspend fun openStream(path: String, uri: URI): InputStream? = when (uri.scheme?.lowercase()) {
        "file" -> try {
            withContext(Dispatchers.IO) {
                Path.of(uri).inputStream()
            }
        } catch (_: NoSuchFileException) {
            null
        }

        "http", "https" -> {
            openHttp(path, uri)
        }

        else -> withContext(Dispatchers.IO) {
            uri.toURL().openStream()
        }
    }

    private suspend fun openHttp(path: String, uri: URI): InputStream? {
        logger.debug("{}::openHttp - {}", this, uri)

        val cache = cache ?: return fetchUncached(uri)

        val entry = cache.lookup(path)

        if (entry != null && entry.fresh) {
            logger.debug("{}::openHttp CACHE HIT - {}", this, uri)
            return entry.open()
        }

        logger.debug("{}::openHttp CACHE {} - {}", this, if (entry == null) "MISS" else "STALE", uri)

        val response = try {
            send(uri, entry?.metadata)
        } catch (e: IOException) {
            if (entry == null) throw e

            logger.warn("{}::openHttp failed to fetch {}, serving stale cache entry", this, uri, e)
            return entry.open()
        }

        val status = response.statusCode()

        return when {
            status == 304 && entry != null -> {
                response.closeBody()
                logger.debug("{}::openHttp NOT MODIFIED - {}", this, uri)
                cache.refresh(entry, CacheControl.fromHeaders(response.headers())).open()
            }

            status in 200..299 -> {
                val cacheControl = CacheControl.fromHeaders(response.headers())

                if (cacheControl.noStore) {
                    cache.remove(path)
                    return response.body()
                }

                when (val result = cache.store(path, response.body(), cacheControl)) {
                    is RepoCacheStoreResult.Success -> result.entry.open()

                    is RepoCacheStoreResult.Error -> {
                        // the response body was consumed by the failed store, so it has to be fetched again
                        logger.warn("{}::openHttp failed to cache {}, fetching uncached", this, uri, result.error)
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
                logger.warn("{}::openHttp HTTP {} for {}, serving stale cache entry", this, status, uri)
                entry.open()
            }

            else -> {
                response.closeBody()
                throw IOException("HTTP $status for $uri")
            }
        }
    }

    private suspend fun fetchUncached(uri: URI): InputStream? {
        logger.debug("{}::openHttp FETCH - {}", this, uri)

        val response = send(uri, null)

        return when (val status = response.statusCode()) {
            in 200..299 -> response.body()

            404 -> {
                response.closeBody()
                null
            }

            else -> {
                response.closeBody()
                throw IOException("HTTP $status for $uri")
            }
        }
    }

    private suspend fun send(uri: URI, validators: CacheMetadata?): HttpResponse<InputStream> {
        val builder = HttpRequest.newBuilder(uri)
            .timeout(30.seconds.toJavaDuration())
            .GET()

        validators?.etag?.let { builder.header("If-None-Match", it) }
        validators?.lastModified?.let { builder.header("If-Modified-Since", it) }

        val request = builder.build()

        return withContext(Dispatchers.IO) {
            httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
        }
    }

    private suspend fun HttpResponse<InputStream>.closeBody() = withContext(Dispatchers.IO) {
        body().close()
    }
}
