package work.lclpnet.gaco.assetv2

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import work.lclpnet.gaco.assetv2.config.AssetLock

class VersionLocksTest {

    @Test
    fun global_appliesToAllRepos() {
        val locks = VersionLocks(listOf(AssetLock("maps/a", "2")))

        assertEquals("2", locks.lockedVersion("maps/a", "x"))
        assertEquals("2", locks.lockedVersion("maps/a", "y"))
        assertNull(locks.lockedVersion("maps/b", "x"))
    }

    @Test
    fun repoSpecific_onlyAppliesToRepo() {
        val locks = VersionLocks(listOf(AssetLock("maps/a", "2", repo = "x")))

        assertEquals("2", locks.lockedVersion("maps/a", "x"))
        assertNull(locks.lockedVersion("maps/a", "y"))
    }

    @Test
    fun repoSpecific_overridesGlobal() {
        val locks = VersionLocks(listOf(AssetLock("maps/a", "2", repo = "x"), AssetLock("maps/a", "1")))

        assertEquals("2", locks.lockedVersion("maps/a", "x"))
        assertEquals("1", locks.lockedVersion("maps/a", "y"))
    }

    @Test
    fun paths_normalized() {
        val locks = VersionLocks(listOf(AssetLock("/maps/a/", "2")))

        assertEquals("2", locks.lockedVersion("maps/a", "x"))
    }

    @Test
    fun duplicate_rejected() {
        assertThrows<IllegalArgumentException> {
            VersionLocks(listOf(AssetLock("maps/a", "1"), AssetLock("maps/a/", "2")))
        }

        assertThrows<IllegalArgumentException> {
            VersionLocks(listOf(AssetLock("maps/a", "1", repo = "x"), AssetLock("maps/a", "2", repo = "x")))
        }
    }
}
