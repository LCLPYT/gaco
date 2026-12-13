package work.lclpnet.gaco.assetv2

import work.lclpnet.gaco.assetv2.config.AssetLock

/**
 * Pins assets to exact versions.
 *
 * A lock with a repository id only applies to that repository and takes precedence over a lock without one.
 * A lock without a repository id applies to all repositories.
 */
class VersionLocks(locks: Collection<AssetLock>) {

    private val global: Map<String, String>
    private val perRepo: Map<Pair<String, String>, String>

    init {
        val global = mutableMapOf<String, String>()
        val perRepo = mutableMapOf<Pair<String, String>, String>()

        for (lock in locks) {
            val asset = normalizeAssetPath(lock.asset)

            val previous = if (lock.repo == null) {
                global.put(asset, lock.version)
            } else {
                perRepo.put(asset to lock.repo, lock.version)
            }

            require(previous == null) {
                "Duplicate version lock for asset ${lock.asset}${lock.repo?.let { " in repo $it" } ?: ""}"
            }
        }

        this.global = global
        this.perRepo = perRepo
    }

    /** @return The version the asset is locked to in the given repository, or `null` if it is not locked. */
    fun lockedVersion(assetPath: String, repoId: String): String? {
        val asset = normalizeAssetPath(assetPath)

        return perRepo[asset to repoId] ?: global[asset]
    }

    fun isEmpty(): Boolean = global.isEmpty() && perRepo.isEmpty()

    override fun toString(): String = "VersionLocks{global=$global, perRepo=$perRepo}"

    companion object {
        @JvmField
        val NONE = VersionLocks(listOf())
    }
}

/** Removes leading and trailing slashes from an asset path. */
fun normalizeAssetPath(path: String): String = path.trim('/')
