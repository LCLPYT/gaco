package work.lclpnet.gaco.assetv2

import com.sun.net.httpserver.Headers
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import work.lclpnet.gaco.assetv2.config.RepositoryAuth
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Path
import java.util.*
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.writeText

class UriRepoTransportAuthTest {

    private val logger = LoggerFactory.getLogger(UriRepoTransportAuthTest::class.java)

    private lateinit var origin: TestServer
    private lateinit var other: TestServer

    @BeforeEach
    fun setUp() {
        origin = TestServer()
        other = TestServer()
    }

    @AfterEach
    fun tearDown() {
        origin.stop()
        other.stop()
    }

    private val bearer = RepositoryAuth.Header(value = "Bearer secret")

    private fun transport(auth: RepositoryAuth?, root: URI = origin.root) = UriRepoTransport(root, logger, auth = auth)

    private suspend fun UriRepoTransport.read(path: String) = getFile(path)?.use { it.readAllBytes().decodeToString() }

    @Test
    fun header_sent() = runTest {
        origin.handler = { TestResponse(200, "ok") }

        assertEquals("ok", transport(bearer).read("file.txt"))
        assertEquals("Bearer secret", origin.requests.single().getFirst("Authorization"))
    }

    @Test
    fun header_customName() = runTest {
        origin.handler = { TestResponse(200, "ok") }

        transport(RepositoryAuth.Header("X-Token", "secret")).read("file.txt")

        val headers = origin.requests.single()
        assertEquals("secret", headers.getFirst("X-Token"))
        assertNull(headers.getFirst("Authorization"))
    }

    @Test
    fun basic_sent() = runTest {
        origin.handler = { TestResponse(200, "ok") }

        transport(RepositoryAuth.Basic("user", "pässword")).read("file.txt")

        val expected = "Basic " + Base64.getEncoder().encodeToString("user:pässword".toByteArray(Charsets.UTF_8))
        assertEquals(expected, origin.requests.single().getFirst("Authorization"))
    }

    @Test
    fun noAuth_noHeader() = runTest {
        origin.handler = { TestResponse(200, "ok") }

        transport(null).read("file.txt")

        assertNull(origin.requests.single().getFirst("Authorization"))
    }

    @Test
    fun redirect_sameOrigin_keepsAuth() = runTest {
        origin.handler = { [path, _] ->
            if (path == "/repo/old.txt") TestResponse(302, headers = mapOf("Location" to "/repo/new.txt"))
            else TestResponse(200, "moved")
        }

        assertEquals("moved", transport(bearer).read("old.txt"))
        assertEquals(listOf("Bearer secret", "Bearer secret"), origin.requests.map { it.getFirst("Authorization") })
    }

    @Test
    fun redirect_otherOrigin_dropsAuth() = runTest {
        origin.handler = { TestResponse(307, headers = mapOf("Location" to other.root.resolve("file.txt").toString())) }
        other.handler = { TestResponse(200, "cdn") }

        assertEquals("cdn", transport(bearer).read("file.txt"))
        assertEquals("Bearer secret", origin.requests.single().getFirst("Authorization"))
        assertNull(other.requests.single().getFirst("Authorization"))
    }

    @Test
    fun redirect_otherOriginAndBack_authOnlyAtOrigin() = runTest {
        origin.handler = { [path, _] ->
            if (path == "/repo/a.txt") TestResponse(302, headers = mapOf("Location" to other.root.resolve("b.txt").toString()))
            else TestResponse(200, "back")
        }
        other.handler = { TestResponse(302, headers = mapOf("Location" to origin.root.resolve("c.txt").toString())) }

        assertEquals("back", transport(bearer).read("a.txt"))
        assertEquals(listOf("Bearer secret", "Bearer secret"), origin.requests.map { it.getFirst("Authorization") })
        assertNull(other.requests.single().getFirst("Authorization"))
    }

    @Test
    fun redirect_notFound() = runTest {
        origin.handler = { [path, _] ->
            if (path == "/repo/old.txt") TestResponse(301, headers = mapOf("Location" to "/repo/new.txt"))
            else TestResponse(404)
        }

        assertNull(transport(bearer).read("old.txt"))
    }

    @Test
    fun redirect_loop_throws() = runTest {
        origin.handler = { TestResponse(302, headers = mapOf("Location" to "/repo/file.txt")) }

        assertThrows<IOException> { transport(bearer).read("file.txt") }
        assertEquals(6, origin.requests.size)
    }

    @Test
    fun redirect_toNonHttp_throws() = runTest {
        origin.handler = { TestResponse(302, headers = mapOf("Location" to "file:///etc/passwd")) }

        assertThrows<IOException> { transport(bearer).read("file.txt") }
    }

    @Test
    fun absolutePath_otherOrigin_rejected() = runTest {
        other.handler = { TestResponse(200, "other") }

        // root.resolve() of an absolute uri would leave the origin, so absolute uris are rejected
        assertThrows<IllegalArgumentException> { transport(bearer).read(other.root.resolve("file.txt").toString()) }
        assertTrue(other.requests.isEmpty())
    }

    @Test
    fun plainHttp_withAuth_rejected() {
        assertThrows<IllegalArgumentException> { transport(bearer, URI("http://example.com/repo/")) }
        assertThrows<IllegalArgumentException> { transport(bearer, URI("http://10.0.0.1/repo/")) }
    }

    @Test
    fun plainHttp_withoutAuth_allowed() {
        assertDoesNotThrow { transport(null, URI("http://example.com/repo/")) }
    }

    @Test
    fun plainHttp_loopback_allowed() {
        for (host in listOf("localhost", "LOCALHOST", "127.0.0.1", "[::1]")) {
            assertDoesNotThrow { transport(bearer, URI("http://$host:8080/repo/")) }
        }
    }

    @Test
    fun https_withAuth_allowed() {
        assertDoesNotThrow { transport(bearer, URI("https://example.com/repo/")) }
    }

    @Test
    fun localFile_withAuth_ignored(@TempDir dir: Path) = runTest {
        dir.resolve("file.txt").writeText("ok")

        val transport = assertDoesNotThrow { transport(bearer, dir.toUri()) }

        assertEquals("ok", transport.read("file.txt"))
    }

    @Test
    fun invalidHeader_rejected_withoutValueInMessage() {
        val e = assertThrows<IllegalArgumentException> {
            transport(RepositoryAuth.Header("Bad Header", "secret"), URI("https://example.com/"))
        }
        assertFalse(e.message!!.contains("secret"))

        assertThrows<IllegalArgumentException> {
            transport(RepositoryAuth.Header(value = "secret\r\nX-Injected: 1"), URI("https://example.com/"))
        }
    }

    @Test
    fun toString_hidesCredentials() {
        val transport = transport(RepositoryAuth.Basic("user", "hunter2"), URI("https://me:pw@example.com/repo/"))
        val str = transport.toString()

        assertFalse(str.contains("hunter2"))
        assertFalse(str.contains("me:pw"))
        assertTrue(str.contains("example.com/repo/"))
    }

    @Test
    fun httpError_messageHidesUserInfo() = runTest {
        origin.handler = { TestResponse(403) }
        val root = URI("http://me:pw@127.0.0.1:${origin.port}/repo/")

        val e = assertThrows<IOException> { transport(null, root).read("file.txt") }
        assertFalse(e.message!!.contains("me:pw"))
    }

    private data class TestResponse(val status: Int, val body: String = "", val headers: Map<String, String> = emptyMap())

    private class TestServer {
        val requests = CopyOnWriteArrayList<Headers>()

        @Volatile
        var handler: (Pair<String, Headers>) -> TestResponse = { TestResponse(404) }

        private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                exchange.use {
                    requests.add(it.requestHeaders)

                    val response = handler(it.requestURI.path to it.requestHeaders)
                    response.headers.forEach { [k, v] -> it.responseHeaders.add(k, v) }

                    val body = response.body.toByteArray()

                    if (body.isEmpty()) {
                        it.sendResponseHeaders(response.status, -1)
                    } else {
                        it.sendResponseHeaders(response.status, body.size.toLong())
                        it.responseBody.write(body)
                    }
                }
            }
            start()
        }

        val port: Int get() = server.address.port
        val root: URI get() = URI("http://127.0.0.1:$port/repo/")

        fun stop() = server.stop(0)
    }
}
