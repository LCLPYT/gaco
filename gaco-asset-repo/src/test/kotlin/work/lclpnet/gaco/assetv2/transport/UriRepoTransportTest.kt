package work.lclpnet.gaco.assetv2.transport

import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.SimpleFileServer
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class UriRepoTransportTest {

    private val logger = LoggerFactory.getLogger(UriRepoTransportTest::class.java)

    @TempDir
    lateinit var dir: Path

    private lateinit var server: HttpServer
    private lateinit var httpRoot: URI

    @BeforeEach
    fun setUp() {
        dir.resolve("sub").createDirectories()
        dir.resolve("sub/file.txt").writeText("hello")

        server = SimpleFileServer.createFileServer(
            InetSocketAddress("127.0.0.1", 0),
            dir,
            SimpleFileServer.OutputLevel.NONE,
        )

        server.start()
        httpRoot = URI("http://127.0.0.1:${server.address.port}/")
    }

    @AfterEach
    fun tearDown() = server.stop(0)

    private fun transport(root: URI) = UriRepoTransport(root, logger)

    @Test
    fun getFile_http_existing() = runTest {
        val content = transport(httpRoot).getFile("sub/file.txt")?.use { it.readAllBytes().decodeToString() }
        assertEquals("hello", content)
    }

    @Test
    fun getFile_http_missing() = runTest {
        assertNull(transport(httpRoot).getFile("sub/missing.txt"))
    }

    @Test
    fun getFile_file_existing() = runTest {
        val content = transport(dir.toUri()).getFile("sub/file.txt")?.use { it.readAllBytes().decodeToString() }
        assertEquals("hello", content)
    }

    @Test
    fun getFile_file_missing() = runTest {
        assertNull(transport(dir.toUri()).getFile("sub/missing.txt"))
    }

    @Test
    fun getUri_http() = runTest {
        assertEquals("http://127.0.0.1:${server.address.port}/sub/file.txt", transport(httpRoot).getUri("sub/file.txt").toString())
    }

    @Test
    fun getUri_http_rootWithoutTrailingSlash() = runTest {
        val root = URI("http://example.com/repo")
        assertEquals(URI("http://example.com/repo/sub/file.txt"), transport(root).getUri("sub/file.txt"))
    }

    @Test
    fun getUri_file() = runTest {
        assertEquals(dir.resolve("sub/file.txt").toUri(), transport(dir.toUri()).getUri("sub/file.txt"))
    }
}
