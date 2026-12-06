package work.lclpnet.gaco.assetv2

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

    private fun openStream(uri: URI): InputStream? = when (uri.scheme?.lowercase()) {
        "file" -> try {
            Path.of(uri).inputStream()
        } catch (_: NoSuchFileException) {
            null
        }

        "http", "https" -> {
            val request = HttpRequest.newBuilder(uri)
                .timeout(30.seconds.toJavaDuration())
                .GET()
                .build()

            val response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream())

            when (response.statusCode()) {
                in 200..299 -> {
                    response.body()
                }

                404 -> null

                else -> {
                    response.body().close()
                    throw IOException("HTTP ${response.statusCode()} for $uri")
                }
            }
        }

        else -> uri.toURL().openStream()
    }
}