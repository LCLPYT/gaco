package work.lclpnet.gaco.assetv2

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ProvidedVersionsTest {

    @Test
    fun noConstraints_satisfied() {
        assertTrue(ProvidedVersions.EMPTY.satisfies(mapOf()))
        assertTrue(ProvidedVersions.of(mapOf("minecraft" to "26.3")).satisfies(mapOf()))
    }

    @Test
    fun missingKey_notSatisfied() {
        val reasons = mutableListOf<String>()

        val res = ProvidedVersions.of(mapOf("minecraft" to "26.3"))
            .satisfies(mapOf("map_format" to ">=2"), reasons::add)

        assertFalse(res)
        assertEquals(1, reasons.size)
        assertTrue("map_format" in reasons[0])
    }

    @Test
    fun semver_greaterOrEqual() {
        val constraint = mapOf("minecraft" to ">=26.3")

        assertFalse(provides("minecraft" to "26.2").satisfies(constraint))
        assertTrue(provides("minecraft" to "26.3").satisfies(constraint))
        assertTrue(provides("minecraft" to "26.3.1").satisfies(constraint))
        assertTrue(provides("minecraft" to "26.10").satisfies(constraint))
        assertTrue(provides("minecraft" to "27.0").satisfies(constraint))
    }

    @Test
    fun semver_lessOrEqual() {
        val constraint = mapOf("minecraft" to "<=26.1")

        assertTrue(provides("minecraft" to "26.0").satisfies(constraint))
        assertTrue(provides("minecraft" to "26.1").satisfies(constraint))
        assertFalse(provides("minecraft" to "26.1.1").satisfies(constraint))
        assertFalse(provides("minecraft" to "26.2").satisfies(constraint))
    }

    @Test
    fun semver_range() {
        val constraint = mapOf("minecraft" to ">=26.1 <26.3")

        assertFalse(provides("minecraft" to "26.0").satisfies(constraint))
        assertTrue(provides("minecraft" to "26.1").satisfies(constraint))
        assertTrue(provides("minecraft" to "26.2.5").satisfies(constraint))
        assertFalse(provides("minecraft" to "26.3").satisfies(constraint))
    }

    @Test
    fun semver_exact() {
        val constraint = mapOf("minecraft" to "26.3")

        assertTrue(provides("minecraft" to "26.3").satisfies(constraint))
        assertFalse(provides("minecraft" to "26.3.1").satisfies(constraint))
    }

    @Test
    fun semver_tildeAndCaret() {
        assertTrue(provides("minecraft" to "26.3.4").satisfies(mapOf("minecraft" to "~26.3")))
        assertFalse(provides("minecraft" to "26.4").satisfies(mapOf("minecraft" to "~26.3")))
        assertTrue(provides("minecraft" to "26.9").satisfies(mapOf("minecraft" to "^26.3")))
        assertFalse(provides("minecraft" to "27.0").satisfies(mapOf("minecraft" to "^26.3")))
    }

    @Test
    fun wildcard_alwaysSatisfiedIfPresent() {
        assertTrue(provides("minecraft" to "26.3").satisfies(mapOf("minecraft" to "*")))
        assertFalse(ProvidedVersions.EMPTY.satisfies(mapOf("minecraft" to "*")))
    }

    @Test
    fun int_comparison() {
        val constraint = mapOf("map_format" to ">=4")

        assertFalse(provides("map_format" to 3).satisfies(constraint))
        assertTrue(provides("map_format" to 4).satisfies(constraint))
        assertTrue(provides("map_format" to 10).satisfies(constraint))
        assertTrue(provides("map_format" to 10L).satisfies(constraint))
    }

    @Test
    fun int_asString_equalToInt() {
        assertEquals(provides("map_format" to 4), provides("map_format" to "4"))
        assertTrue(provides("map_format" to "4").satisfies(mapOf("map_format" to "4")))
    }

    @Test
    fun multipleConstraints_allMustMatch() {
        val versions = provides("minecraft" to "26.3", "map_format" to 4)

        assertTrue(versions.satisfies(mapOf("minecraft" to ">=26.3", "map_format" to ">=4")))
        assertFalse(versions.satisfies(mapOf("minecraft" to ">=26.3", "map_format" to ">=5")))
        assertFalse(versions.satisfies(mapOf("minecraft" to ">=26.4", "map_format" to ">=4")))
    }

    @Test
    fun unconstrainedKeys_areIgnored() {
        val versions = provides("minecraft" to "26.3", "map_format" to 4)

        assertTrue(versions.satisfies(mapOf("minecraft" to ">=26.1")))
    }

    @Test
    fun mismatch_reportsReason() {
        val reasons = mutableListOf<String>()

        provides("minecraft" to "26.2").satisfies(mapOf("minecraft" to ">=26.3"), reasons::add)

        assertEquals(1, reasons.size)
        assertTrue(">=26.3" in reasons[0])
        assertTrue("26.2" in reasons[0])
    }

    @Test
    fun invalidConstraint_notSatisfied() {
        val reasons = mutableListOf<String>()

        val res = provides("minecraft" to "26.3").satisfies(mapOf("minecraft" to ">=26..3"), reasons::add)

        assertFalse(res)
        assertEquals(1, reasons.size)
    }

    @Test
    fun decimalValue_rejected() {
        assertThrows<IllegalArgumentException> { provides("minecraft" to 26.1) }
        assertThrows<IllegalArgumentException> { provides("minecraft" to 26.1f) }
    }

    @Test
    fun unsupportedType_rejected() {
        assertThrows<IllegalArgumentException> { provides("minecraft" to true) }
        assertThrows<IllegalArgumentException> { provides("minecraft" to listOf("26.1")) }
    }

    @Test
    fun overrides_laterValueWins() {
        val app = mapOf<String, Any>("minecraft" to "26.2", "map_format" to 3)
        val config = mapOf<String, Any>("minecraft" to "26.3")

        val versions = ProvidedVersions.of(app + config)

        assertTrue(versions.satisfies(mapOf("minecraft" to ">=26.3", "map_format" to "3")))
    }

    private fun provides(vararg pairs: Pair<String, Any>) = ProvidedVersions.of(mapOf(*pairs))
}
