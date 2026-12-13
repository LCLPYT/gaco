package work.lclpnet.gaco.assetv2

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.Logger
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
    val cache: RepoCache?,
    val logger: Logger,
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

        return openStream(uri)
    }

    override suspend fun getUri(path: String): URI {
        logger.debug("{}::getUri {}", this, path)

        return root.resolve(path)
    }

    override fun toString(): String {
        return "UriRepoTransport{root=$root}"
    }

    private suspend fun openStream(uri: URI): InputStream? = when (uri.scheme?.lowercase()) {
        "file" -> try {
            withContext(Dispatchers.IO) {
                Path.of(uri).inputStream()
            }
        } catch (_: NoSuchFileException) {
            null
        }

        "http", "https" -> {
            openHttp(uri)
        }

        else -> withContext(Dispatchers.IO) {
            uri.toURL().openStream()
        }
    }

    private suspend fun openHttp(uri: URI): InputStream? {
        logger.debug("{}::openHttp - {}", this, uri)

        when (val cacheResult = cache?.openCachedStream(uri)) {
            is RepoCacheStreamResult.Hit -> {
                logger.debug("{}::openHttp CACHE HIT - {}", this, uri)
                return cacheResult.stream
            }

            RepoCacheStreamResult.Miss -> logger.debug("{}::openHttp CACHE MISS - {}", this, uri)

            null -> {}
        }

        logger.debug("{}::openHttp FETCH - {}", this, uri)

        val request = HttpRequest.newBuilder(uri)
            .timeout(30.seconds.toJavaDuration())
            .GET()
            .build()

        // TODO handle connection errors and use cached responses if possible
        val response = withContext(Dispatchers.IO) {
            httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
        }

        return when (response.statusCode()) {
            in 200..299 -> {
                // TODO support cache no-store
                val data = response.body()

                if (cache == null) {
                    return data
                }

                // TODO support cache control
                val cacheControl = CacheControl()

                // TODO store is responsible for closing upstream connection?
                when (val storeResult = cache.store(uri, data, cacheControl)) {
                    is RepoCacheStoreResult.Success -> storeResult.stream

                    is RepoCacheStoreResult.Error -> {
                        logger.debug("{}::openHttp failed to store cache data of {}", this, uri, storeResult.error)
                        data  // TODO this could be (partially) consumed; maybe reconnect?
                    }
                }
            }

            404 -> null

            else -> {
                withContext(Dispatchers.IO) {
                    response.body().close()
                }

                throw IOException("HTTP ${response.statusCode()} for $uri")
            }
        }
    }
}