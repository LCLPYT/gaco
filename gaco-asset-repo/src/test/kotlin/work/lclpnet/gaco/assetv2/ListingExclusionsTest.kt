package work.lclpnet.gaco.assetv2

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ListingExclusionsTest {

    private fun excluded(pattern: String, path: String) = ListingExclusions(listOf(pattern)).isExcluded(path)

    @Test
    fun exactPath() {
        assertTrue(excluded("maps/spleef/arena", "maps/spleef/arena"))
        assertTrue(excluded("maps/spleef/arena", "/maps/spleef/arena/"))
        assertFalse(excluded("maps/spleef/arena", "maps/spleef/arena2"))
        assertFalse(excluded("maps/spleef/arena", "maps/spleef/arena/sub"))
    }

    @Test
    fun star_withinOneSegment() {
        assertTrue(excluded("maps/spleef/test_*", "maps/spleef/test_a"))
        assertTrue(excluded("maps/spleef/test_*", "maps/spleef/test_"))
        assertFalse(excluded("maps/spleef/test_*", "maps/spleef/test_a/b"))
        assertFalse(excluded("maps/spleef/test_*", "maps/spleef/other"))
        assertTrue(excluded("maps/*/arena", "maps/spleef/arena"))
        assertFalse(excluded("maps/*/arena", "maps/a/b/arena"))
    }

    @Test
    fun doubleStar_atEnd_matchesChildrenOnly() {
        assertTrue(excluded("maps/experimental/**", "maps/experimental/a"))
        assertTrue(excluded("maps/experimental/**", "maps/experimental/a/b/c"))
        assertFalse(excluded("maps/experimental/**", "maps/experimental"))
        assertFalse(excluded("maps/experimental/**", "maps/experimental2/a"))
    }

    @Test
    fun doubleStar_inMiddle_matchesZeroOrMoreSegments() {
        assertTrue(excluded("maps/**/arena", "maps/arena"))
        assertTrue(excluded("maps/**/arena", "maps/spleef/arena"))
        assertTrue(excluded("maps/**/arena", "maps/a/b/arena"))
        assertFalse(excluded("maps/**/arena", "maps/a/arena2"))
    }

    @Test
    fun doubleStar_atStart() {
        assertTrue(excluded("**/arena", "arena"))
        assertTrue(excluded("**/arena", "maps/spleef/arena"))
        assertFalse(excluded("**/arena", "maps/spleef/arena/x"))
    }

    @Test
    fun doubleStar_alone_matchesEverything() {
        assertTrue(excluded("**", "a"))
        assertTrue(excluded("**", "a/b/c"))
    }

    @Test
    fun regexCharacters_matchLiterally() {
        assertTrue(excluded("maps/a.b+(c)", "maps/a.b+(c)"))
        assertFalse(excluded("maps/a.b", "maps/axb"))
    }

    @Test
    fun emptyPattern_rejected() {
        assertThrows<IllegalArgumentException> { ListingExclusions(listOf("/")) }
    }

    @Test
    fun none_excludesNothing() {
        assertFalse(ListingExclusions.NONE.isExcluded("maps/spleef/arena"))
    }
}
