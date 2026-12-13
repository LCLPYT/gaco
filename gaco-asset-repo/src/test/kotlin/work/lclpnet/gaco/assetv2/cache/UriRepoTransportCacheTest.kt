package work.lclpnet.gaco.assetv2.cache

import com.sun.net.httpserver.Headers
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import work.lclpnet.gaco.assetv2.UriRepoTransport
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class UriRepoTransportCacheTest {

    private val logger = LoggerFactory.getLogger(UriRepoTransportCacheTest::class.java)

    @TempDir
    lateinit var cacheDir: Path

    private val clock = MutableClock(Instant.parse("2026-01-01T00:00:00Z"))

    private val requests = CopyOnWriteArrayList<Request>()

    @Volatile
    private var handler: (Request) -> Response = { Response(404) }

    private lateinit var server: HttpServer
    private lateinit var root: URI

    @BeforeEach
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

        server.createContext("/") { exchange ->
            exchange.use {
                val request = Request(it.requestURI.path.removePrefix("/repo/"), it.requestHeaders)
                requests.add(request)

                val response = handler(request)
                response.headers.forEach { [k, v] -> it.responseHeaders.add(k, v) }

                val body = response.body.toByteArray()

                if (response.status == 304 || body.isEmpty()) {
                    it.sendResponseHeaders(response.status, -1)
                } else {
                    it.sendResponseHeaders(response.status, body.size.toLong())
                    it.responseBody.write(body)
                }
            }
        }

        server.start()
        root = URI("http://127.0.0.1:${server.address.port}/repo/")
    }

    @AfterEach
    fun tearDown() = server.stop(0)

    private val cache by lazy { RepoCache(cacheDir, logger, clock, defaultMaxAge = 1.hours) }

    private fun transport() = UriRepoTransport(root, logger, cache)

    private suspend fun UriRepoTransport.read(path: String) = getFile(path)?.use { it.readAllBytes().decodeToString() }

    @Test
    fun immutable_fetchedOnce() = runTest {
        handler = { Response(200, "map") }
        val path = "maps/spleef/arena/@1/map.json"

        assertEquals("map", transport().read(path))
        assertEquals("map", transport().read(path))
        assertEquals(1, requests.size)

        clock.advance(1000.hours)
        assertEquals("map", transport().read(path))
        assertEquals(1, requests.size)
    }

    @Test
    fun expirable_freshServedFromCache() = runTest {
        handler = { Response(200, "v1") }
        val path = "maps/spleef/asset.yml"

        assertEquals("v1", transport().read(path))
        clock.advance(30.minutes)
        assertEquals("v1", transport().read(path))
        assertEquals(1, requests.size)
    }

    @Test
    fun expirable_staleRevalidated_notModified() = runTest {
        val path = "maps/spleef/asset.yml"
        handler = { req ->
            if (req.headers.getFirst("If-None-Match") == "\"v1\"") Response(304)
            else Response(200, "v1", mapOf("ETag" to "\"v1\"", "Last-Modified" to "Wed, 21 Oct 2015 07:28:00 GMT"))
        }

        assertEquals("v1", transport().read(path))
        clock.advance(2.hours)
        assertEquals("v1", transport().read(path))

        assertEquals(2, requests.size)
        assertEquals("\"v1\"", requests[1].headers.getFirst("If-None-Match"))
        assertEquals("Wed, 21 Oct 2015 07:28:00 GMT", requests[1].headers.getFirst("If-Modified-Since"))

        // 304 reset the expiry
        assertEquals("v1", transport().read(path))
        assertEquals(2, requests.size)
    }

    @Test
    fun expirable_staleRevalidated_modified() = runTest {
        val path = "maps/spleef/asset.yml"
        handler = { Response(200, "v1", mapOf("ETag" to "\"v1\"")) }

        assertEquals("v1", transport().read(path))
        clock.advance(2.hours)

        handler = { Response(200, "v2", mapOf("ETag" to "\"v2\"")) }
        assertEquals("v2", transport().read(path))
        assertEquals("\"v2\"", cache.lookup(path)?.metadata?.etag)
    }

    @Test
    fun expirable_maxAgeHeaderRespected() = runTest {
        val path = "maps/spleef/asset.yml"
        handler = { Response(200, "v1", mapOf("Cache-Control" to "max-age=10")) }

        transport().read(path)
        clock.advance(11.seconds)
        transport().read(path)

        assertEquals(2, requests.size)
    }

    @Test
    fun notFound_dropsCacheEntry() = runTest {
        val path = "maps/spleef/asset.yml"
        handler = { Response(200, "v1") }

        transport().read(path)
        clock.advance(2.hours)

        handler = { Response(404) }
        assertNull(transport().read(path))
        assertNull(cache.lookup(path))
    }

    @Test
    fun serverError_servesStale() = runTest {
        val path = "maps/spleef/asset.yml"
        handler = { Response(200, "v1") }

        transport().read(path)
        clock.advance(2.hours)

        handler = { Response(503) }
        assertEquals("v1", transport().read(path))
    }

    @Test
    fun serverError_withoutCacheEntry_throws() = runTest {
        handler = { Response(500) }
        assertThrows<IOException> { transport().read("maps/spleef/asset.yml") }
    }

    @Test
    fun offline_servesStale() = runTest {
        val path = "maps/spleef/asset.yml"
        handler = { Response(200, "v1") }

        transport().read(path)
        clock.advance(2.hours)

        server.stop(0)
        assertEquals("v1", transport().read(path))
    }

    @Test
    fun offline_withoutCacheEntry_throws() = runTest {
        server.stop(0)
        assertThrows<IOException> { transport().read("maps/spleef/asset.yml") }
    }

    @Test
    fun noStore_notCached() = runTest {
        val path = "maps/spleef/asset.yml"
        handler = { Response(200, "v1", mapOf("Cache-Control" to "no-store")) }

        assertEquals("v1", transport().read(path))
        assertNull(cache.lookup(path))

        assertEquals("v1", transport().read(path))
        assertEquals(2, requests.size)
    }

    @Test
    fun storeFailure_fallsBackToUncachedFetch() = runTest {
        val path = "maps/spleef/@1/map.json"
        handler = { Response(200, "map") }

        // a regular file where the cache's "files" directory should be makes every store fail
        cacheDir.resolve("files").writeText("blocker")

        assertEquals("map", transport().read(path))
        assertEquals(2, requests.size)
    }

    @Test
    fun noCache_transportFetchesDirectly() = runTest {
        handler = { Response(200, "map") }
        val transport = UriRepoTransport(root, logger)

        assertEquals("map", transport.read("maps/spleef/@1/map.json"))
        assertEquals("map", transport.read("maps/spleef/@1/map.json"))
        assertEquals(2, requests.size)
        assertEquals(emptyList<Path>(), cacheDir.listDirectoryEntries())
    }

    private data class Response(val status: Int, val body: String = "", val headers: Map<String, String> = emptyMap())

    private data class Request(val path: String, val headers: Headers)
}
