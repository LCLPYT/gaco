package work.lclpnet.gaco.assetv2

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
    fun close_thenGetFile_throws() = runTest {
        for (root in listOf(httpRoot, dir.toUri())) {
            val transport = transport(root)
            transport.close()

            assertThrows(IllegalStateException::class.java) {
                kotlinx.coroutines.runBlocking { transport.getFile("sub/file.txt") }
            }
        }
    }

    @Test
    fun close_returnedStreamStaysReadable() = runTest {
        val transport = transport(httpRoot)
        val stream = transport.getFile("sub/file.txt")!!

        transport.close()

        assertEquals("hello", stream.use { it.readAllBytes().decodeToString() })
    }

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
    fun getFile_invalidPath_throws() = runTest {
        for (path in listOf("../outside.txt", "sub/../../outside.txt", "/etc/passwd", "//example.com/x", "C:/x", "sub\\file.txt", "")) {
            for (root in listOf(httpRoot, dir.toUri())) {
                assertThrows(IllegalArgumentException::class.java, { kotlinx.coroutines.runBlocking { transport(root).getFile(path) } }, path)
            }
        }
    }

    @Test
    fun getFile_specialCharacters_encoded() = runTest {
        dir.resolve("sub/my file #1?.txt").writeText("special")

        for (root in listOf(httpRoot, dir.toUri())) {
            val content = transport(root).getFile("sub/my file #1?.txt")?.use { it.readAllBytes().decodeToString() }
            assertEquals("special", content, root.toString())
        }
    }

    @Test
    fun unsupportedScheme_throws() {
        for (root in listOf("jar:file:/repo.jar!/assets/", "ftp://example.com/repo/", "mailto:someone@example.com", "custom:/repo/")) {
            assertThrows(IllegalArgumentException::class.java, { transport(URI(root)) }, root)
        }
    }

    @Test
    fun root_withoutTrailingSlash_slashAdded() {
        assertEquals(URI("http://example.com/repo/"), transport(URI("http://example.com/repo")).root)
        assertEquals(URI("http://example.com/repo/"), transport(URI("http://example.com/repo/")).root)
    }
}
