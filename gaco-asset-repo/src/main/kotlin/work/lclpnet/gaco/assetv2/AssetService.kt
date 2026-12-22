package work.lclpnet.gaco.assetv2

import com.charleskorn.kaml.decodeFromStream
import kotlinx.coroutines.*
import org.slf4j.Logger
import work.lclpnet.gaco.assetv2.model.Asset
import work.lclpnet.gaco.assetv2.model.AssetListing
import work.lclpnet.gaco.assetv2.model.AssetVersion
import work.lclpnet.gaco.assetv2.model.toListingItem
import work.lclpnet.gaco.assetv2.model.resolved.ResolvedAsset
import work.lclpnet.gaco.assetv2.model.resolved.ResolvedListing
import work.lclpnet.gaco.assetv2.model.resolved.ResolvedListingItem
import work.lclpnet.gaco.assetv2.util.VersioningScheme
import work.lclpnet.gaco.assetv2.util.assetPathError
import work.lclpnet.gaco.assetv2.util.ownedFuture
import work.lclpnet.gaco.assetv2.util.repoPathError
import java.io.InputStream
import java.util.concurrent.CompletableFuture

/**
 * Fetches assets given repositories.
 */
class AssetService(
    val repos: List<AssetRepo>,
    val logger: Logger,
    /** The versions provided by the consumer, used to check the `depends` constraints of asset versions. */
    val provides: ProvidedVersions = ProvidedVersions.EMPTY,
    /** Pins assets to exact versions. */
    val locks: VersionLocks = VersionLocks.NONE,
    /** Assets hidden from [getListing]. They can still be fetched directly. */
    val exclusions: ListingExclusions = ListingExclusions.NONE,
) : AutoCloseable {

    private val javaScopeDelegate = lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    private val javaScope by javaScopeDelegate

    /**
     * Open an input stream to a file of an asset.
     * @param asset The asset path, without the asset version and without the target file.
     * @param file The file to open within the resolved asset.
     * @return An input stream with the assets file content or an error result if no asset could be found.
     * On success, the caller owns the stream and must close it.
     */
    suspend fun get(asset: String, file: String): AssetFetchResult {
        logger.debug("AssetService::get {} {}", asset, file)

        val assetPath = normalizeAssetPath(asset)

        (assetPathError(assetPath) ?: repoPathError(file))?.let { reason ->
            logger.debug("AssetService::get invalid path: {}", reason)
            return AssetFetchResult.InvalidPath(reason)
        }

        val candidates = when (val res = resolveAsset(assetPath)) {
            is AssetResolveResult.Success -> res.candidates
            is AssetResolveResult.AssetNotFound -> return AssetFetchResult.AssetNotFound
            is AssetResolveResult.NoCompatibleVersionFound -> return AssetFetchResult.NoCompatibleVersionFound
            is AssetResolveResult.LockedVersionUnavailable -> return AssetFetchResult.LockedVersionUnavailable
            is AssetResolveResult.RepoUnavailable -> return AssetFetchResult.RepoUnavailable
        }

        logger.debug("AssetService::get resolved asset {}", candidates.first())

        // the resolved version has identical content in every repository that provides it (assumption by spec).
        // if a repository fails, the file can be fetched from the next one.
        for (resolved in candidates) {
            val path = resolved.filePath(file)

            val data = try {
                resolved.repo.getFile(path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.error("Asset repository {} failed to fetch {}", resolved.repo.id, path, e)
                continue
            } ?: run {
                logger.debug("AssetService::get file {} not found for asset {}", file, resolved)
                return AssetFetchResult.FileNotFound
            }

            logger.debug("AssetService::get successfully fetched {} from repo {}", path, resolved.repo)

            return AssetFetchResult.Success(data)
        }

        return AssetFetchResult.RepoUnavailable
    }

    /**
     * Fetch a listing of assets at the given path.
     * Merges listings from each repository.
     * @param assetPath The path to the asset listing.
     * @return A [ResolvedListing] of all matching assets from all repositories or an error result if something failed.
     */
    suspend fun getListing(assetPath: String): AssetListingResult {
        logger.debug("AssetService::getListing {}", assetPath)

        val assetPath = normalizeAssetPath(assetPath)

        assetPathError(assetPath)?.let { reason ->
            logger.debug("AssetService::getListing invalid path: {}", reason)
            return AssetListingResult.InvalidPath(reason)
        }

        // fetch listing from every repo in parallel
        val repoListings = coroutineScope {
            repos.map { repo ->
                async {
                    guardRepo(repo, "fetch listing $assetPath", null) {
                        getListingFromRepo(repo, assetPath)
                    }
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

        return AssetListingResult.Success(ResolvedListing(filtered))
    }

    /**
     * Java-friendly variant of [get].
     * On success, the caller owns the stream and must close it.
     * Cancelling the returned future cancels the fetch.
     * If the fetch succeeded nevertheless, the stream is closed.
     */
    fun getAsync(asset: String, file: String): CompletableFuture<AssetFetchResult> =
        javaScope.ownedFuture(onDropped = { (it as? AssetFetchResult.Success)?.data?.close() }) {
            get(asset, file)
        }

    /**
     * Java-friendly variant of [getListing].
     * Cancelling the returned future cancels the request.
     */
    fun getListingAsync(assetPath: String): CompletableFuture<AssetListingResult> =
        javaScope.ownedFuture {
            getListing(assetPath)
        }

    /**
     * Cancel pending requests of [getAsync] and [getListingAsync] and close all repositories.
     * Streams previously returned by [get] stay valid and are still owned by their callers.
     */
    override fun close() {
        if (javaScopeDelegate.isInitialized()) {
            javaScope.cancel()
        }

        var error: Exception? = null

        for (repo in repos) {
            try {
                repo.close()
            } catch (e: Exception) {
                error?.addSuppressed(e) ?: run { error = e }
            }
        }

        error?.let { throw it }
    }

    private suspend fun resolveAsset(path: String): AssetResolveResult {
        logger.debug("AssetService::resolveAsset {}", path)

        // for each repo, fetch the latest compatible asset in parallel
        val assetResults = coroutineScope {
            repos.map { repo ->
                async {
                    guardRepo(repo, "resolve asset $path", RepoAssetResult.RepoUnavailable) {
                        resolveAssetFromRepo(repo, path)
                    }
                }
            }.awaitAll()
        }

        val resolvedAssets = assetResults.filterIsInstance<RepoAssetResult.Success>().map { it.resolved }

        if (resolvedAssets.isEmpty()) {
            val repoUnavailable = assetResults.any { it == RepoAssetResult.RepoUnavailable }
            val lockUnavailable = assetResults.any { it == RepoAssetResult.LockedVersionUnavailable }
            val noneCompatible = assetResults.any { it == RepoAssetResult.NoCompatibleVersionFound }

            return when {
                repoUnavailable -> AssetResolveResult.RepoUnavailable
                lockUnavailable -> AssetResolveResult.LockedVersionUnavailable
                noneCompatible -> AssetResolveResult.NoCompatibleVersionFound
                else -> AssetResolveResult.AssetNotFound
            }
        }

        // repositories should use the same versioning scheme for an asset. If they don't, the first repo's scheme wins
        val first = resolvedAssets.first()
        val scheme = VersioningScheme.detect(first.version.id)
            ?: throw IllegalStateException("Impossible state: Resolved version ${first.version.id} has no versioning scheme")

        val comparable = resolvedAssets.filter { candidate ->
            (VersioningScheme.detect(candidate.version.id) == scheme).also { sameScheme ->
                if (!sameScheme) {
                    logger.warn(
                        "Ignoring version {} of asset {} in asset repository {}, as repository {} uses a different versioning scheme for it",
                        candidate.version.id, path, candidate.repo.id, first.repo.id,
                    )
                }
            }
        }

        // now pick latest asset among all repos. maxWith keeps the first maximum
        val latestAsset = comparable.maxWith { x, y ->
            scheme.compareRaw(x.version.id, y.version.id)
        }

        // other repositories that provide the same version, in priority order
        val alternatives = comparable.filter {
            it !== latestAsset && scheme.compareRaw(it.version.id, latestAsset.version.id) == 0
        }

        return AssetResolveResult.Success(listOf(latestAsset) + alternatives)
    }

    private suspend fun resolveAssetFromRepo(
        repo: AssetRepo,
        path: String
    ): RepoAssetResult {
        val asset = repo.getAsset(path) ?: run {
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
        val asset = repo.getAsset(assetPath) ?: run {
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
                AssetRepo.REPO_YAML.decodeFromStream<AssetListing>(it)
            }
        } ?: run {
            logger.debug("AssetService::getListing listing file {} not found in repo {}", path, repo)
            return null
        }

        logger.debug("AssetService::getListing fetched listing {} from repo {}: {}", assetPath, repo, listing)

        val validItems = listing.items.filter { item ->
            val error = assetPathError(normalizeAssetPath(item.asset)) ?: return@filter true

            logger.warn("Ignoring item of listing {} in asset repository {}: {}", assetPath, repo.id, error)
            false
        }

        return RepoListing(listing.copy(items = validItems.toSet()), repo)
    }

    /**
     * Runs [block] for a single repository.
     * If it fails, the error is logged and [fallback] is returned
     */
    private inline fun <T> guardRepo(repo: AssetRepo, action: String, fallback: T, block: () -> T): T {
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Asset repository {} failed to {}", repo.id, action, e)
            fallback
        }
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

    override fun toString(): String = "AssetService{repos=$repos}"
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
    /** @param data The file content. The receiver owns the stream and must close it. */
    data class Success(val data: InputStream) : AssetFetchResult
    object AssetNotFound : AssetFetchResult
    object NoCompatibleVersionFound : AssetFetchResult
    object FileNotFound : AssetFetchResult

    /** The asset is locked to a version that doesn't exist or doesn't satisfy its constraints in any repository. */
    object LockedVersionUnavailable : AssetFetchResult

    /** A repository failed (e.g. it is unreachable) and no other repository could provide the asset. */
    object RepoUnavailable : AssetFetchResult

    /** The asset path or file path is invalid, e.g. it contains `..` or a reserved name. */
    data class InvalidPath(val reason: String) : AssetFetchResult
}

sealed interface AssetListingResult {
    data class Success(val listing: ResolvedListing) : AssetListingResult

    /** The asset path is invalid, e.g. it contains `..` or a reserved name. */
    data class InvalidPath(val reason: String) : AssetListingResult
}

private sealed interface AssetResolveResult {
    /** @param candidates Repositories providing the resolved version, in priority order. */
    data class Success(val candidates: List<ResolvedAsset>) : AssetResolveResult
    object AssetNotFound : AssetResolveResult
    object NoCompatibleVersionFound : AssetResolveResult
    object LockedVersionUnavailable : AssetResolveResult
    object RepoUnavailable : AssetResolveResult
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
    object RepoUnavailable : RepoAssetResult
}
