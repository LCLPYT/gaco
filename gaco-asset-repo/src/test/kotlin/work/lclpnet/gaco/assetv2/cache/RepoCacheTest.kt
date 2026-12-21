package work.lclpnet.gaco.assetv2.cache

import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.slf4j.LoggerFactory
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.walk
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

class RepoCacheTest {

    private val logger = LoggerFactory.getLogger(RepoCacheTest::class.java)

    @TempDir
    lateinit var dir: Path

    private val clock = MutableClock(Instant.parse("2026-01-01T00:00:00Z"))

    private fun cache() = RepoCache(dir, logger, clock, defaultMaxAge = 1.hours)

    @Test
    fun store_cancelled_closesData() = runTest {
        val input = TrackingStream(ByteArrayInputStream("data".toByteArray()))

        val job = launch {
            cancel()
            cache().store("maps/spleef/asset.yml", input, CacheControl())
        }

        job.join()

        assertTrue(job.isCancelled)
        assertTrue(input.closed)
    }

    @Test
    fun lookup_missing() = runTest {
        assertNull(cache().lookup("maps/spleef/asset.yml"))
    }

    @Test
    fun store_immutable_isAlwaysFresh() = runTest {
        val cache = cache()
        val path = "maps/spleef/@1/index.yml"

        val stored = assertSuccess(cache.store(path, stream("items: []"), CacheControl(maxAge = Duration.ZERO)))
        assertTrue(stored.fresh)
        assertNull(stored.metadata)

        clock.advance(1000.hours)

        val entry = assertNotNull(cache.lookup(path))
        assertTrue(entry.fresh)
        assertEquals("items: []", entry.read())
    }

    @Test
    fun store_writesInsideRootDir() = runTest {
        val cache = cache()
        val stored = assertSuccess(cache.store("maps/spleef/@1/index.yml", stream("x"), CacheControl()))

        assertTrue(stored.file.startsWith(dir))
        assertEquals("x", stored.file.readText())
    }

    @Test
    fun store_expirable_freshUntilDefaultMaxAge() = runTest {
        val cache = cache()
        val path = "maps/spleef/asset.yml"

        assertSuccess(cache.store(path, stream("versions: []"), CacheControl()))

        clock.advance(59.minutes)
        assertTrue(assertNotNull(cache.lookup(path)).fresh)

        clock.advance(1.minutes)
        val stale = assertNotNull(cache.lookup(path))
        assertFalse(stale.fresh)
        assertEquals("versions: []", stale.read())
    }

    @Test
    fun store_expirable_respectsMaxAge() = runTest {
        val cache = cache()
        val path = "maps/spleef/asset.yml"

        assertSuccess(cache.store(path, stream("a"), CacheControl(maxAge = 10.seconds)))

        clock.advance(9.seconds)
        assertTrue(assertNotNull(cache.lookup(path)).fresh)

        clock.advance(1.seconds)
        assertFalse(assertNotNull(cache.lookup(path)).fresh)
    }

    @Test
    fun store_expirable_noCacheIsImmediatelyStale() = runTest {
        val cache = cache()
        val path = "maps/spleef/asset.yml"

        val stored = assertSuccess(cache.store(path, stream("a"), CacheControl(maxAge = 1.hours, noCache = true)))
        assertFalse(stored.fresh)
        assertFalse(assertNotNull(cache.lookup(path)).fresh)
    }

    @Test
    fun store_expirable_persistsMetadata() = runTest {
        val path = "maps/spleef/asset.yml"
        val cc = CacheControl(maxAge = 30.seconds, etag = "\"v1\"", lastModified = "Wed, 21 Oct 2015 07:28:00 GMT")

        assertSuccess(cache().store(path, stream("a"), cc))

        // fresh instance, reads metadata from disk
        val metadata = assertNotNull(cache().lookup(path)?.metadata)
        assertEquals(clock.instant(), metadata.fetchedAt)
        assertEquals("\"v1\"", metadata.etag)
        assertEquals("Wed, 21 Oct 2015 07:28:00 GMT", metadata.lastModified)
        assertEquals(30.seconds, metadata.maxAge)
    }

    @Test
    fun store_overwritesExisting() = runTest {
        val cache = cache()
        val path = "maps/spleef/asset.yml"

        assertSuccess(cache.store(path, stream("old"), CacheControl(etag = "\"old\"")))
        assertSuccess(cache.store(path, stream("new"), CacheControl()))

        val entry = assertNotNull(cache.lookup(path))
        assertEquals("new", entry.read())
        assertNull(entry.metadata?.etag)
    }

    @Test
    fun store_closesInput() = runTest {
        val input = TrackingStream(stream("a"))
        assertSuccess(cache().store("maps/spleef/asset.yml", input, CacheControl()))
        assertTrue(input.closed)
    }

    @Test
    fun store_failingInput_returnsErrorAndKeepsNoPartialFile() = runTest {
        val cache = cache()
        val path = "maps/spleef/@1/world.tar.xz"
        val input = TrackingStream(FailingStream("partial"))

        val result = cache.store(path, input, CacheControl())

        assertInstanceOf(RepoCacheStoreResult.Error::class.java, result)
        assertTrue(input.closed)
        assertNull(cache.lookup(path))
        assertEquals(emptyList<Path>(), dir.walk().filter { it.fileName.toString().endsWith(".tmp") }.toList())
    }

    @Test
    fun store_failingInput_keepsPreviousImmutableContent() = runTest {
        val cache = cache()
        val path = "maps/spleef/@1/world.tar.xz"

        assertSuccess(cache.store(path, stream("complete"), CacheControl()))
        cache.store(path, FailingStream("partial"), CacheControl())

        assertEquals("complete", assertNotNull(cache.lookup(path)).read())
    }

    @Test
    fun lookup_expirableWithoutMetadata_isStale() = runTest {
        val cache = cache()
        val path = "maps/spleef/asset.yml"

        assertSuccess(cache.store(path, stream("a"), CacheControl()))
        dir.resolve("meta").listDirectoryEntries().forEach { it.toFile().delete() }

        val entry = assertNotNull(cache.lookup(path))
        assertFalse(entry.fresh)
        assertNull(entry.metadata)
    }

    @Test
    fun lookup_corruptMetadata_isStale() = runTest {
        val cache = cache()
        val path = "maps/spleef/asset.yml"

        assertSuccess(cache.store(path, stream("a"), CacheControl()))
        dir.resolve("meta").listDirectoryEntries().forEach { it.toFile().writeText("path=$path\nfetchedAt=garbage") }

        val entry = assertNotNull(cache.lookup(path))
        assertFalse(entry.fresh)
        assertNull(entry.metadata)
    }

    @Test
    fun refresh_resetsFetchedAtAndKeepsValidators() = runTest {
        val cache = cache()
        val path = "maps/spleef/asset.yml"

        assertSuccess(cache.store(path, stream("a"), CacheControl(maxAge = 10.seconds, etag = "\"v1\"")))
        clock.advance(1.hours)

        val stale = assertNotNull(cache.lookup(path))
        assertFalse(stale.fresh)

        val refreshed = cache.refresh(stale, CacheControl())
        assertTrue(refreshed.fresh)
        assertEquals(clock.instant(), refreshed.metadata?.fetchedAt)
        assertEquals("\"v1\"", refreshed.metadata?.etag)
        assertEquals(10.seconds, refreshed.metadata?.maxAge)

        assertTrue(assertNotNull(cache.lookup(path)).fresh)
    }

    @Test
    fun refresh_replacesValidatorsIfPresent() = runTest {
        val cache = cache()
        val path = "maps/spleef/asset.yml"

        assertSuccess(cache.store(path, stream("a"), CacheControl(etag = "\"v1\"")))
        val entry = assertNotNull(cache.lookup(path))

        val refreshed = cache.refresh(entry, CacheControl(maxAge = 5.seconds, etag = "\"v2\""))
        assertEquals("\"v2\"", refreshed.metadata?.etag)
        assertEquals(5.seconds, refreshed.metadata?.maxAge)
    }

    @Test
    fun remove_deletesFileAndMetadata() = runTest {
        val cache = cache()
        val path = "maps/spleef/asset.yml"

        val stored = assertSuccess(cache.store(path, stream("a"), CacheControl()))
        cache.remove(path)

        assertNull(cache.lookup(path))
        assertFalse(stored.file.exists())
        assertEquals(emptyList<Path>(), dir.resolve("meta").listDirectoryEntries())
    }

    @Test
    fun remove_missing_noError() = runTest {
        cache().remove("maps/spleef/asset.yml")
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "/etc/passwd", "../outside", "maps/../../outside", "maps//asset.yml", "maps/./asset.yml", "maps\\asset.yml", "C:/x", "maps/"])
    fun invalidPath_rejected(path: String) = runTest {
        val cache = cache()

        assertThrows<IllegalArgumentException> { cache.lookup(path) }
        assertThrows<IllegalArgumentException> { cache.remove(path) }

        val input = TrackingStream(stream("a"))
        assertThrows<IllegalArgumentException> { cache.store(path, input, CacheControl()) }
        assertTrue(input.closed)
    }

    private fun assertSuccess(result: RepoCacheStoreResult): RepoCacheEntry =
        assertInstanceOf(RepoCacheStoreResult.Success::class.java, result).entry

    private fun <T> assertNotNull(value: T?): T {
        Assertions.assertNotNull(value)
        return value!!
    }

    private suspend fun RepoCacheEntry.read() = open().use { it.readAllBytes().decodeToString() }

    private fun stream(content: String) = ByteArrayInputStream(content.toByteArray())

    private class FailingStream(prefix: String) : InputStream() {
        private val delegate = ByteArrayInputStream(prefix.toByteArray())

        override fun read(): Int = delegate.read().takeIf { it != -1 } ?: throw IOException("connection reset")
    }

    private class TrackingStream(private val delegate: InputStream) : InputStream() {
        var closed = false

        override fun read(): Int = delegate.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = delegate.read(b, off, len)

        override fun close() {
            closed = true
            delegate.close()
        }
    }
}

class MutableClock(private var now: Instant) : Clock() {
    fun advance(duration: Duration) {
        now = now.plus(duration.toJavaDuration())
    }

    override fun getZone(): ZoneOffset = ZoneOffset.UTC
    override fun withZone(zone: ZoneId?) = this
    override fun instant(): Instant = now
}
