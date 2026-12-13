package work.lclpnet.gaco.assetv2.cache

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class CacheControlTest {

    @Test
    fun parse_null() {
        assertEquals(CacheControl(), CacheControl.parse(null))
    }

    @Test
    fun parse_maxAge() {
        val cc = CacheControl.parse("public, max-age=3600")
        assertEquals(3600.seconds, cc.maxAge)
        assertEquals(3600.seconds, cc.effectiveMaxAge)
        assertFalse(cc.noStore)
        assertFalse(cc.noCache)
    }

    @Test
    fun parse_maxAge_quotedAndCaseInsensitive() {
        assertEquals(60.seconds, CacheControl.parse("Max-Age=\"60\"").maxAge)
    }

    @Test
    fun parse_maxAge_invalidIgnored() {
        assertNull(CacheControl.parse("max-age=abc").maxAge)
        assertNull(CacheControl.parse("max-age=-5").maxAge)
        assertNull(CacheControl.parse("max-age").maxAge)
    }

    @Test
    fun parse_noStore() {
        assertTrue(CacheControl.parse("no-store").noStore)
    }

    @Test
    fun parse_noCache_forcesZeroMaxAge() {
        val cc = CacheControl.parse("no-cache, max-age=3600")
        assertTrue(cc.noCache)
        assertEquals(Duration.ZERO, cc.effectiveMaxAge)
    }

    @Test
    fun parse_validators() {
        val cc = CacheControl.parse(null, etag = " \"abc\" ", lastModified = "Wed, 21 Oct 2015 07:28:00 GMT")
        assertEquals("\"abc\"", cc.etag)
        assertEquals("Wed, 21 Oct 2015 07:28:00 GMT", cc.lastModified)
    }

    @Test
    fun parse_blankValidatorsAreNull() {
        val cc = CacheControl.parse(null, etag = " ", lastModified = "")
        assertNull(cc.etag)
        assertNull(cc.lastModified)
    }
}
