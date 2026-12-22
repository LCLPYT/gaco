package work.lclpnet.gaco.asset

import org.slf4j.Logger
import work.lclpnet.gaco.asset.cache.RepoCache
import work.lclpnet.gaco.asset.config.AssetRepoConfig
import work.lclpnet.gaco.asset.config.RepositoryConfig
import work.lclpnet.kibu.assets.OsUtil
import java.net.URI
import java.net.URISyntaxException
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * Creates an [AssetService] from the client config.
 *
 * @param cacheDir Root directory of the repository caches. Each repository is cached in `<cacheDir>/<repo id>`.
 * If `null`, cache is disabled.
 * @param workingDir Directory that local repository paths are resolved against.
 */
public class AssetServiceFactory @JvmOverloads constructor(
    public val logger: Logger,
    public val cacheDir: Path?,
    public val workingDir: Path = Path.of(""),
) {

    /**
     * Create an [AssetService] for the given config.
     *
     * @param config The client config.
     * @param provides Versions provided by the app. Values from the config's `provides` override them.
     * @throws IllegalArgumentException If a value of [provides] is invalid. If the config is not validated, it may also throw if the config contains invalid items.
     */
    @JvmOverloads
    public fun create(config: AssetRepoConfig, provides: Map<String, Any> = mapOf()): AssetService {
        val providedVersions = ProvidedVersions.of(provides + config.provides)

        val seenIds = mutableSetOf<String>()

        val repos = config.repositories.mapNotNull { repoConfig ->
            if (!repoConfig.enabled) {
                logger.debug("Asset repository {} is disabled", repoConfig.id)
                return@mapNotNull null
            }

            if (!isValidId(repoConfig.id)) {
                logger.error("Skipping asset repository with invalid id '{}', allowed characters are A-Z a-z 0-9 _ . -", repoConfig.id)
                return@mapNotNull null
            }

            // case-insensitive, as cache directories of ids differing in case would collide on some file systems...
            if (!seenIds.add(repoConfig.id.lowercase())) {
                logger.error("Skipping asset repository {}, as its id is already in use", repoConfig.id)
                return@mapNotNull null
            }

            createRepo(repoConfig)
        }

        val repoIds = repos.map { it.id }.toSet()

        val locks = config.locks.filter { lock ->
            if (lock.repo == null || lock.repo in repoIds) return@filter true

            logger.warn("Ignoring version lock of asset {}, as asset repository {} doesn't exist or is not active", lock.asset, lock.repo)
            false
        }

        return AssetService(
            repos = repos,
            logger = logger,
            provides = providedVersions,
            locks = VersionLocks(locks),
            exclusions = ListingExclusions(config.exclude),
        )
    }

    private fun createRepo(config: RepositoryConfig): AssetRepo? {
        val root = resolveRoot(config.uri) ?: run {
            logger.error("Skipping asset repository {}, as its uri '{}' is invalid", config.id, config.uri)
            return null
        }

        val transport = try {
            UriRepoTransport(root, logger, createCache(config, root), config.auth)
        } catch (e: IllegalArgumentException) {
            logger.error("Skipping asset repository {}: {}", config.id, e.message)
            return null
        }

        return AssetRepo(config.id, transport, logger)
    }

    private fun createCache(config: RepositoryConfig, root: URI): RepoCache? {
        if (!config.cache || cacheDir == null) return null

        // local repositories should not be cached
        if (root.scheme?.lowercase() !in CACHEABLE_SCHEMES) return null

        return RepoCache(cacheDir.resolve(config.id), logger)
    }

    /** Resolve a repository uri, which is either an absolute URI or a local path. */
    private fun resolveRoot(uri: String): URI? {
        val parsed = try {
            URI(uri)
        } catch (_: URISyntaxException) {
            null
        }

        // single letter schemes are Windows drive letters, e.g. C:/assets (who uses Windows anyways??)
        if (parsed?.scheme != null && parsed.scheme.length > 1) {
            return parsed
        }

        return try {
            workingDir.resolve(uri).toAbsolutePath().normalize().toUri()
        } catch (_: InvalidPathException) {
            null
        }
    }

    private fun isValidId(id: String): Boolean = ID_PATTERN.matches(id) && id != "." && id != ".."

    public companion object {
        private val ID_PATTERN = Regex("[A-Za-z0-9_.-]+")
        private val CACHEABLE_SCHEMES = setOf("http", "https")

        @JvmStatic
        public fun getSharedCacheDir(type: String): Path = OsUtil.getCacheDir()
            .resolve("mc-game-commons")
            .resolve("assets")
            .resolve(type)
    }
}
