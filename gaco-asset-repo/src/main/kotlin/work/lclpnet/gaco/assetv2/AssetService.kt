package work.lclpnet.gaco.assetv2

import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.decodeFromStream
import kotlinx.coroutines.*
import org.slf4j.Logger
import work.lclpnet.gaco.assetv2.model.Asset
import work.lclpnet.gaco.assetv2.model.AssetListing
import work.lclpnet.gaco.assetv2.model.AssetVersion
import work.lclpnet.gaco.assetv2.model.toListingItem
import work.lclpnet.gaco.assetv2.resolved.ResolvedAsset
import work.lclpnet.gaco.assetv2.resolved.ResolvedListing
import work.lclpnet.gaco.assetv2.resolved.ResolvedListingItem
import java.io.InputStream

class AssetService(
    val repos: List<AssetRepo>,
    val logger: Logger,
    /** The versions provided by the consumer, used to check the `depends` constraints of asset versions. */
    val provides: ProvidedVersions = ProvidedVersions.EMPTY,
    /** Pins assets to exact versions. */
    val locks: VersionLocks = VersionLocks.NONE,
    /** Assets hidden from [getListing]. They can still be fetched directly. */
    val exclusions: ListingExclusions = ListingExclusions.NONE,
) {

    /**
     * Open an input stream to a file of an asset.
     * @param asset The asset path, without the asset version and without the target file.
     * @param file The file to open within the resolved asset.
     * @return An input stream with the assets file content or an error result if no asset could be found.
     */
    suspend fun get(asset: String, file: String): AssetFetchResult {
        logger.debug("AssetService::get {} {}", asset, file)

        val resolved = when (val res = resolveAsset(asset)) {
            is AssetResolveResult.Success -> res.resolved
            is AssetResolveResult.AssetNotFound -> return AssetFetchResult.AssetNotFound
            is AssetResolveResult.NoCompatibleVersionFound -> return AssetFetchResult.NoCompatibleVersionFound
            is AssetResolveResult.LockedVersionUnavailable -> return AssetFetchResult.LockedVersionUnavailable
        }

        logger.debug("AssetService::get resolved asset {}", resolved)

        val path = resolved.filePath(file)

        val data = resolved.repo.getFile(path) ?: run {
            logger.debug("AssetService::get file {} not found for asset {}", file, resolved)
            return AssetFetchResult.FileNotFound
        }

        logger.debug("AssetService::get successfully fetched {}", path)

        return AssetFetchResult.Success(data)
    }

    /**
     * Fetch a listing of assets at the given path.
     * Merges listings from each repository.
     * @param assetPath The path to the asset listing.
     * @return A [ResolvedListing], with all matching assets from all repositories.
     */
    suspend fun getListing(assetPath: String): ResolvedListing {
        logger.debug("AssetService::getListing {}", assetPath)
        
        // fetch listing from every repo in parallel
        val repoListings = coroutineScope {
            repos.map { repo ->
                async {
                    getListingFromRepo(repo, assetPath)
                }
            }.awaitAll().filterNotNull()
        }

        // now merge list among repos, with dedup
        val resolved = repoListings.flatMap { repoListing ->
            repoListing.listing.items.map {
                ResolvedListingItem(
                    item = it.toListingItem(),
                    repo = repoListing.repo,
                )
            }
        }

        logger.debug("AssetService::getListing resolved listings: {}", resolved)

        val deduped = resolved.distinctBy { normalizeAssetPath(it.item.asset) }

        logger.debug("AssetService::getListing deduped listings: {}", deduped)

        val filtered = deduped.filterNot { exclusions.isExcluded(it.item.asset) }.toSet()

        if (filtered.size != deduped.size) {
            logger.debug("AssetService::getListing excluded {} items", deduped.size - filtered.size)
        }

        return ResolvedListing(filtered)
    }

    private suspend fun resolveAsset(path: String): AssetResolveResult {
        logger.debug("AssetService::resolveAsset {}", path)

        // for each repo, fetch the latest compatible asset in parallel
        val assetResults = coroutineScope {
            repos.map { repo ->
                async {
                    resolveAssetFromRepo(repo, path)
                }
            }.awaitAll()
        }

        val resolvedAssets = assetResults.filterIsInstance<RepoAssetResult.Success>().map { it.resolved }

        if (resolvedAssets.isEmpty()) {
            val lockUnavailable = assetResults.any { it == RepoAssetResult.LockedVersionUnavailable }
            val noneCompatible = assetResults.any { it == RepoAssetResult.NoCompatibleVersionFound }

            return when {
                lockUnavailable -> AssetResolveResult.LockedVersionUnavailable
                noneCompatible -> AssetResolveResult.NoCompatibleVersionFound
                else -> AssetResolveResult.AssetNotFound
            }
        }

        // now pick latest asset among all repos
        val versionComparator = versionComparator(resolvedAssets.map { it.version }, logger)
            ?: throw IllegalStateException("Impossible state: Expected a version comparator for non empty version list")

        val latestAsset = resolvedAssets.maxWith { x, y ->
            versionComparator.compare(x.version, y.version)
        }

        return AssetResolveResult.Success(latestAsset)
    }

    private suspend fun resolveAssetFromRepo(
        repo: AssetRepo,
        path: String
    ): RepoAssetResult {
        val asset = try {
            repo.getAsset(path)
        } catch (e: Throwable) {
            if (e is CancellationException) {
                throw e
            }

            logger.error("AssetService::resolveAsset failed to request asset {} from repo {}", path, repo, e)

            return RepoAssetResult.AssetNotFound
        } ?: run {
            logger.debug("AssetService::resolveAsset didn't find asset {} in repo {}", path, repo)
            return RepoAssetResult.AssetNotFound
        }

        logger.debug("AssetService::resolveAsset found asset {} in repo {}", path, repo)

        val lockedVersion = locks.lockedVersion(path, repo.id)

        val version = pickAssetVersion(asset, path, lockedVersion) ?: run {
            if (lockedVersion != null) {
                logger.debug("AssetService::resolveAsset locked version {} of asset {} is unavailable in repo {}", lockedVersion, path, repo)
                return RepoAssetResult.LockedVersionUnavailable
            }

            logger.debug("AssetService::resolveAsset no compatible versions found for asset {} in repo {}", asset, repo)
            return RepoAssetResult.NoCompatibleVersionFound
        }

        return RepoAssetResult.Success(
            ResolvedAsset(
                path = path,
                version = version,
                repo = repo,
            )
        )
    }

    private suspend fun getListingFromRepo(
        repo: AssetRepo,
        assetPath: String,
    ): RepoListing? {
        val asset = try {
            repo.getAsset(assetPath)
        } catch (e: Throwable) {
            if (e is CancellationException) {
                throw e
            }

            logger.error("AssetService::getListing failed to request asset {} from repo {}", assetPath, repo, e)

            return null
        } ?: run {
            logger.debug("AssetService::getListing didn't find asset {} in repo {}", assetPath, repo)
            return null
        }

        logger.debug("AssetService::getListing found asset {} in repo {}", assetPath, repo)

        val lockedVersion = locks.lockedVersion(assetPath, repo.id)

        val version = pickAssetVersion(asset, assetPath, lockedVersion) ?: run {
            if (lockedVersion != null) {
                logger.warn("Listing {} is locked to version {} in asset repository {}, but that version is unavailable", assetPath, lockedVersion, repo.id)
                return null
            }

            logger.debug("AssetService::getListing no compatible versions found for asset {} in repo {}", asset, repo)
            return null
        }

        logger.debug("AssetService::getListing picked {} version {}", asset, version.id)

        val path = ResolvedAsset.buildFilePath(
            assetPath = assetPath,
            version = version.id,
            file = "index.yml",
        )

        val listing = withContext(Dispatchers.IO) {
            repo.getFile(path)?.use {
                Yaml.default.decodeFromStream<AssetListing>(it)
            }
        } ?: run {
            logger.debug("AssetService::getListing listing file {} not found in repo {}", path, repo)
            return null
        }

        logger.debug("AssetService::getListing fetched listing {} from repo {}: {}", assetPath, repo, listing)

        return RepoListing(listing, repo)
    }

    /**
     * Pick the latest version of an asset that satisfies all constraints.
     * @param lockedVersion If not null, only this exact version is considered.
     */
    private fun pickAssetVersion(asset: Asset, assetPath: String, lockedVersion: String?): AssetVersion? {
        logger.debug("AssetService::pickAssetVersion {} {} (locked: {})", assetPath, asset, lockedVersion)

        val versionComparator = versionComparator(asset.versions, logger) ?: return null

        val candidates = if (lockedVersion == null) {
            asset.versions
        } else {
            asset.versions.filter { isSameVersion(it.id, lockedVersion) }
        }

        return candidates
            .filter { version ->
                assetVersionConstraintsMatch(assetPath, version).also { match ->
                    logger.debug("AssetService::pickAssetVersion constraints ${if (match) "" else "don't "}match for asset {} version {}", assetPath, version)
                }
            }
            .sortedWith(versionComparator.reversed())  // latest first
            .firstOrNull()
    }
    
    private fun isSameVersion(id: String, lockedVersion: String): Boolean {
        val scheme = detectVersioningScheme(listOf(AssetVersion(id))) ?: return false

        return try {
            scheme.compareRaw(id, lockedVersion) == 0
        } catch (_: Exception) {
            false  // the locked version has a different format, e.g. a semver lock for an int versioned asset
        }
    }

    private fun assetVersionConstraintsMatch(assetPath: String, version: AssetVersion): Boolean {
        return provides.satisfies(version.depends) { reason ->
            logger.debug("AssetService::pickAssetVersion asset {} version {}: {}", assetPath, version.id, reason)
        }
    }
}

/**
 * Returns a comparator that orders asset versions in ascending order.
 * This supports different versioning schemes; the correct versioning scheme is computed beforehand.
 */
fun versionComparator(versions: List<AssetVersion>, logger: Logger): Comparator<AssetVersion>? {
    if (versions.isEmpty()) {
        logger.debug("AssetService::pickAssetVersion no versions given")
        return null
    }

    val versioningScheme = detectVersioningScheme(versions)
        ?: throw IllegalStateException("Impossible state: Expected a versioning scheme for non empty version list")

    logger.debug("AssetService::pickAssetVersion detected versioning scheme {}", versioningScheme)

    return { x, y ->
        versioningScheme.compareRaw(x.id, y.id)
    }
}

fun detectVersioningScheme(versions: Iterable<AssetVersion>): VersioningScheme<out Any>? {
    // ensure consistent versioning scheme
    return versions.fold(null) { prev, version ->
        val scheme = VersioningScheme.detect(version.id)
            ?: throw IllegalStateException("Unsupported version format: ${version.id}")

        if (prev == null || prev == scheme) {
            scheme
        } else {
            throw IllegalStateException("Inconsistent version format: version ${version.id} implies format $scheme, but previous entries implied $prev")
        }
    }
}

sealed interface AssetFetchResult {
    data class Success(val data: InputStream) : AssetFetchResult
    object AssetNotFound : AssetFetchResult
    object NoCompatibleVersionFound : AssetFetchResult
    object FileNotFound : AssetFetchResult
    /** The asset is locked to a version that doesn't exist or doesn't satisfy its constraints in any repository. */
    object LockedVersionUnavailable : AssetFetchResult
}

private sealed interface AssetResolveResult {
    data class Success(val resolved: ResolvedAsset) : AssetResolveResult
    object AssetNotFound : AssetResolveResult
    object NoCompatibleVersionFound : AssetResolveResult
    object LockedVersionUnavailable : AssetResolveResult
}

private data class RepoListing(
    val listing: AssetListing,
    val repo: AssetRepo,
)

private sealed interface RepoAssetResult {
    data class Success(val resolved: ResolvedAsset) : RepoAssetResult
    object AssetNotFound : RepoAssetResult
    object NoCompatibleVersionFound : RepoAssetResult
    object LockedVersionUnavailable : RepoAssetResult
}