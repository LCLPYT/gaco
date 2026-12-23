package work.lclpnet.gaco.asset

import com.charleskorn.kaml.decodeFromStream
import kotlinx.coroutines.*
import org.slf4j.Logger
import work.lclpnet.gaco.asset.internal.format.AssetListing
import work.lclpnet.gaco.asset.internal.format.RepoYaml
import work.lclpnet.gaco.asset.internal.format.AssetManifest
import work.lclpnet.gaco.asset.internal.format.AssetVersion
import work.lclpnet.gaco.asset.internal.format.toListingItem
import work.lclpnet.gaco.asset.internal.ResolvedAsset
import work.lclpnet.gaco.asset.internal.VersioningScheme
import work.lclpnet.gaco.asset.internal.detectVersioningScheme
import work.lclpnet.gaco.asset.internal.normalizeAssetPath
import work.lclpnet.gaco.asset.internal.versionComparator
import work.lclpnet.gaco.asset.internal.assetPathError
import work.lclpnet.gaco.asset.internal.ownedFuture
import work.lclpnet.gaco.asset.internal.repoPathError
import work.lclpnet.gaco.asset.internal.versionError
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Fetches assets from given repositories.
 */
public class AssetService(
    public val repos: List<AssetRepo>,
    public val logger: Logger,
    /** The versions provided by the consumer, used to check the `depends` constraints of asset versions. */
    public val provides: ProvidedVersions = ProvidedVersions.EMPTY,
    /** Pins assets to exact versions. */
    public val locks: VersionLocks = VersionLocks.NONE,
    /** Assets hidden from [getListing]. They can still be fetched directly. */
    public val exclusions: ListingExclusions = ListingExclusions.NONE,
) : AutoCloseable {

    private val javaScopeDelegate = lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    private val javaScope by javaScopeDelegate
    private val closed = AtomicBoolean(false)

    /**
     * Open an input stream to a file of an asset.
     * Resolves the asset version first, see [resolve].
     * @param asset The asset path, without the asset version and without the target file.
     * @param file The file to open within the resolved asset.
     * @return An input stream with the assets file content or an error result if no asset could be found.
     * On success, the caller owns the stream and must close it.
     * @throws IllegalStateException If this service is closed.
     */
    public suspend fun get(asset: String, file: String): AssetFetchResult {
        checkOpen()

        logger.debug("AssetService::get {} {}", asset, file)

        repoPathError(file)?.let { reason ->
            logger.debug("AssetService::get invalid file path: {}", reason)
            return AssetFetchResult.InvalidPath(reason)
        }

        val candidates = when (val res = resolveCandidates(asset)) {
            is CandidatesResult.Success -> res.candidates
            is CandidatesResult.InvalidPath -> return AssetFetchResult.InvalidPath(res.reason)
            is CandidatesResult.Failure -> return res.kind.toFetchResult(res.problems)
        }

        val problems = mutableListOf<RepoProblem>()

        // the resolved version has identical content in every repository that provides it (assumption by spec).
        // if a repository fails, the file can be fetched from the next one.
        for (resolved in candidates) {
            when (val res = fetchFile(resolved.repo, resolved.toDescriptor(), file)) {
                is AssetFetchResult.RepoUnavailable -> problems += res.problems
                else -> return res
            }
        }

        return AssetFetchResult.RepoUnavailable(problems)
    }

    /**
     * Open an input stream to a file of an exact asset version in a specific repository.
     *
     * @param asset The asset version and the repository to fetch from.
     * @param file The file to open within the asset version.
     * @return An input stream with the file content or an error result.
     * On success, the caller owns the stream and must close it.
     * @throws IllegalStateException If this service is closed.
     */
    public suspend fun get(asset: AssetDescriptor, file: String): AssetFetchResult {
        checkOpen()

        logger.debug("AssetService::get {} {}", asset, file)

        val normalized = asset.copy(path = normalizeAssetPath(asset.path))

        (assetPathError(normalized.path) ?: versionError(normalized.version) ?: repoPathError(file))?.let { reason ->
            logger.debug("AssetService::get invalid path: {}", reason)
            return AssetFetchResult.InvalidPath(reason)
        }

        val repo = repos.firstOrNull { it.id == normalized.repoId } ?: run {
            logger.debug("AssetService::get unknown repository {}", normalized.repoId)
            return AssetFetchResult.RepoNotFound(normalized.repoId)
        }

        return when (val res = fetchFile(repo, normalized, file)) {
            AssetFetchResult.FileNotFound -> explainMissingFile(repo, normalized)
            else -> res
        }
    }

    /**
     * Resolve the version of an asset to use, without fetching any of its files.
     * @param asset The asset path, without the asset version.
     * @return The resolved asset version or an error result.
     * @throws IllegalStateException If this service is closed.
     */
    public suspend fun resolve(asset: String): AssetResolveResult {
        checkOpen()

        logger.debug("AssetService::resolve {}", asset)

        return when (val res = resolveCandidates(asset)) {
            is CandidatesResult.Success -> AssetResolveResult.Success(res.candidates.first().toDescriptor())
            is CandidatesResult.InvalidPath -> AssetResolveResult.InvalidPath(res.reason)
            is CandidatesResult.Failure -> res.kind.toResolveResult(res.problems)
        }
    }

    /**
     * Fetch a listing of assets at the given path.
     * Merges listings from each repository.
     * @param assetPath The path to the asset listing.
     * @return A [ResolvedListing] of all matching assets from all repositories or an error result if no repository
     * could provide the listing.
     * @throws IllegalStateException If this service is closed.
     */
    public suspend fun getListing(assetPath: String): AssetListingResult {
        checkOpen()

        logger.debug("AssetService::getListing {}", assetPath)

        val assetPath = normalizeAssetPath(assetPath)

        assetPathError(assetPath)?.let { reason ->
            logger.debug("AssetService::getListing invalid path: {}", reason)
            return AssetListingResult.InvalidPath(reason)
        }

        // fetch listing from every repo in parallel
        val results = coroutineScope {
            repos.map { repo ->
                async {
                    guardRepo(repo, "fetch listing $assetPath") {
                        getListingFromRepo(repo, assetPath)
                    }
                }
            }.awaitAll()
        }

        val repoListings = results.filterIsInstance<RepoResult.Success<RepoListing>>().map { it.value }
        val problems = results.mapNotNull { it.problem }

        if (repoListings.isEmpty()) {
            return failureKind(results).toListingResult(problems)
        }

        // now merge list among repos, with dedup
        val resolved = repoListings.flatMap { repoListing ->
            repoListing.listing.items.map {
                ResolvedListingItem(
                    item = it.toListingItem(),
                    repoId = repoListing.repo.id,
                )
            }
        }

        logger.debug("AssetService::getListing resolved listings: {}", resolved)

        val deduped = resolved.distinctBy { normalizeAssetPath(it.item.asset) }

        logger.debug("AssetService::getListing deduped listings: {}", deduped)

        val filtered = deduped.filterNot { exclusions.isExcluded(it.item.asset) }

        if (filtered.size != deduped.size) {
            logger.debug("AssetService::getListing excluded {} items", deduped.size - filtered.size)
        }

        return AssetListingResult.Success(ResolvedListing(filtered), problems)
    }

    /**
     * Java-friendly variant of [get].
     * On success, the caller owns the stream and must close it.
     * Cancelling the returned future cancels the fetch.
     * If the fetch succeeded nevertheless, the stream is closed.
     * If the service is closed while the fetch is pending, the future is cancelled.
     * @throws IllegalStateException If this service is closed.
     */
    public fun getAsync(asset: String, file: String): CompletableFuture<AssetFetchResult> = fetchAsync {
        get(asset, file)
    }

    /**
     * Java-friendly variant of [get] with an [AssetDescriptor].
     * On success, the caller owns the stream and must close it.
     * Cancelling the returned future cancels the fetch.
     * If the fetch succeeded nevertheless, the stream is closed.
     * If the service is closed while the fetch is pending, the future is cancelled.
     * @throws IllegalStateException If this service is closed.
     */
    public fun getAsync(asset: AssetDescriptor, file: String): CompletableFuture<AssetFetchResult> = fetchAsync {
        get(asset, file)
    }

    /**
     * Java-friendly variant of [resolve].
     * Cancelling the returned future cancels the request.
     * If the service is closed while the request is pending, the future is cancelled.
     * @throws IllegalStateException If this service is closed.
     */
    public fun resolveAsync(asset: String): CompletableFuture<AssetResolveResult> {
        checkOpen()

        return javaScope.ownedFuture {
            resolve(asset)
        }
    }

    /**
     * Java-friendly variant of [getListing].
     * Cancelling the returned future cancels the request.
     * If the service is closed while the request is pending, the future is cancelled.
     * @throws IllegalStateException If this service is closed.
     */
    public fun getListingAsync(assetPath: String): CompletableFuture<AssetListingResult> {
        checkOpen()

        return javaScope.ownedFuture {
            getListing(assetPath)
        }
    }

    /**
     * Cancel pending requests of [getAsync] and [getListingAsync] and close all repositories.
     * Streams previously returned by [get] stay valid and are still owned by their callers.
     * Afterward, requests fail with an [IllegalStateException].
     * Calling [close] again has no effect.
     */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return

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

    private fun checkOpen() {
        check(!closed.get()) { "$this is closed" }
    }

    /** Runs a fetch for the Java API. A stream that can't be delivered, because the future was cancelled, is closed. */
    private fun fetchAsync(block: suspend () -> AssetFetchResult): CompletableFuture<AssetFetchResult> {
        checkOpen()

        return javaScope.ownedFuture(onDropped = { (it as? AssetFetchResult.Success)?.data?.close() }) {
            block()
        }
    }

    /**
     * Fetch [file] of the asset version [asset] from [repo].
     * @return [AssetFetchResult.Success], [AssetFetchResult.FileNotFound] or [AssetFetchResult.RepoUnavailable].
     */
    private suspend fun fetchFile(repo: AssetRepo, asset: AssetDescriptor, file: String): AssetFetchResult {
        val path = ResolvedAsset.buildFilePath(asset.path, asset.version, file)

        val data = try {
            repo.getFile(path)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Asset repository {} failed to fetch {}", repo.id, path, e)
            return AssetFetchResult.RepoUnavailable(listOf(RepoProblem(repo.id, "Failed to fetch $path: ${e.describe()}")))
        } ?: run {
            logger.debug("AssetService::fetchFile file {} not found for asset {}", file, asset)
            return AssetFetchResult.FileNotFound
        }

        logger.debug("AssetService::fetchFile successfully fetched {} from repo {}", path, repo)

        return AssetFetchResult.Success(data = data, asset = asset)
    }

    private suspend fun explainMissingFile(repo: AssetRepo, asset: AssetDescriptor): AssetFetchResult {
        val manifest = try {
            repo.getManifest(asset.path)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Asset repository {} failed to provide the manifest of asset {}", repo.id, asset.path, e)
            return AssetFetchResult.FileNotFound
        } ?: return AssetFetchResult.AssetNotFound

        if (manifest.versions.none { isSameVersion(it.id, asset.version) }) {
            return AssetFetchResult.VersionNotFound
        }

        return AssetFetchResult.FileNotFound
    }

    /** Normalize and validate the asset path, then resolve the asset version among all repositories. */
    private suspend fun resolveCandidates(asset: String): CandidatesResult {
        val path = normalizeAssetPath(asset)

        assetPathError(path)?.let { reason ->
            logger.debug("AssetService::resolveCandidates invalid path: {}", reason)
            return CandidatesResult.InvalidPath(reason)
        }

        val res = resolveAsset(path)

        if (res is CandidatesResult.Success) {
            logger.debug("AssetService::resolveCandidates resolved asset {}", res.candidates.first())
        }

        return res
    }

    private suspend fun resolveAsset(path: String): CandidatesResult {
        logger.debug("AssetService::resolveAsset {}", path)

        // for each repo, fetch the latest compatible asset in parallel
        val assetResults = coroutineScope {
            repos.map { repo ->
                async {
                    guardRepo(repo, "resolve asset $path") {
                        resolveAssetFromRepo(repo, path)
                    }
                }
            }.awaitAll()
        }

        val resolvedAssets = assetResults.filterIsInstance<RepoResult.Success<ResolvedAsset>>().map { it.value }

        if (resolvedAssets.isEmpty()) {
            return CandidatesResult.Failure(failureKind(assetResults), assetResults.mapNotNull { it.problem })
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

        return CandidatesResult.Success(listOf(latestAsset) + alternatives)
    }

    private suspend fun resolveAssetFromRepo(repo: AssetRepo, path: String): RepoResult<ResolvedAsset> {
        return when (val res = resolveVersionInRepo(repo, path, "resolveAsset")) {
            is RepoResult.Success -> RepoResult.Success(ResolvedAsset(path = path, version = res.value, repo = repo))
            is RepoResult.Failure -> res
        }
    }

    private suspend fun getListingFromRepo(repo: AssetRepo, assetPath: String): RepoResult<RepoListing> {
        val version = when (val res = resolveVersionInRepo(repo, assetPath, "getListing")) {
            is RepoResult.Success -> res.value
            is RepoResult.Failure -> {
                if (res.kind == FailureKind.LOCKED_VERSION_UNAVAILABLE) {
                    logger.warn("Listing {} is locked to an unavailable version in asset repository {}", assetPath, repo.id)
                }

                return res
            }
        }

        logger.debug("AssetService::getListing picked {} version {}", assetPath, version.id)

        val path = ResolvedAsset.buildFilePath(
            assetPath = assetPath,
            version = version.id,
            file = "index.yml",
        )

        val listing = withContext(Dispatchers.IO) {
            repo.getFile(path)?.use {
                RepoYaml.decodeFromStream<AssetListing>(it)
            }
        } ?: run {
            logger.warn("Asset repository {} declares version {} of listing {}, but has no {}", repo.id, version.id, assetPath, path)
            return RepoResult.Failure(FailureKind.REPO_UNAVAILABLE, RepoProblem(repo.id, "Listing file $path is missing"))
        }

        logger.debug("AssetService::getListing fetched listing {} from repo {}: {}", assetPath, repo, listing)

        val validItems = listing.items.filter { item ->
            val error = assetPathError(normalizeAssetPath(item.asset)) ?: return@filter true

            logger.warn("Ignoring item of listing {} in asset repository {}: {}", assetPath, repo.id, error)
            false
        }

        return RepoResult.Success(RepoListing(listing.copy(items = validItems.toSet()), repo))
    }

    /** Find the asset in [repo] and pick the version to use, considering locks and constraints. */
    private suspend fun resolveVersionInRepo(repo: AssetRepo, path: String, action: String): RepoResult<AssetVersion> {
        val manifest = repo.getManifest(path) ?: run {
            logger.debug("AssetService::{} didn't find asset {} in repo {}", action, path, repo)
            return RepoResult.Failure(FailureKind.ASSET_NOT_FOUND, null)
        }

        logger.debug("AssetService::{} found asset {} in repo {}", action, path, repo)

        val lockedVersion = locks.lockedVersion(path, repo.id)

        return when (val pick = pickAssetVersion(manifest, path, lockedVersion)) {
            is VersionPick.Picked -> RepoResult.Success(pick.version)

            is VersionPick.None -> {
                logger.debug("AssetService::{} no version picked for asset {} in repo {}: {}", action, path, repo, pick.reason)

                val kind = if (lockedVersion != null) {
                    FailureKind.LOCKED_VERSION_UNAVAILABLE
                } else {
                    FailureKind.NO_COMPATIBLE_VERSION
                }

                RepoResult.Failure(kind, RepoProblem(repo.id, pick.reason))
            }
        }
    }

    /**
     * Runs [block] for a single repository.
     * If it fails, the error is logged and [FailureKind.REPO_UNAVAILABLE] is returned.
     */
    private inline fun <T> guardRepo(repo: AssetRepo, action: String, block: () -> RepoResult<T>): RepoResult<T> {
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Asset repository {} failed to {}", repo.id, action, e)
            RepoResult.Failure(FailureKind.REPO_UNAVAILABLE, RepoProblem(repo.id, "Failed to $action: ${e.describe()}"))
        }
    }

    /**
     * Pick the latest version of an asset that satisfies all constraints.
     * @param lockedVersion If not null, only this exact version is considered.
     */
    private fun pickAssetVersion(manifest: AssetManifest, assetPath: String, lockedVersion: String?): VersionPick {
        logger.debug("AssetService::pickAssetVersion {} {} (locked: {})", assetPath, manifest, lockedVersion)

        val versionComparator = versionComparator(manifest.versions, logger)
            ?: return VersionPick.None("Asset $assetPath declares no versions")

        val candidates = if (lockedVersion == null) {
            manifest.versions
        } else {
            manifest.versions.filter { isSameVersion(it.id, lockedVersion) }
        }

        if (lockedVersion != null && candidates.isEmpty()) {
            return VersionPick.None("Asset $assetPath is locked to version $lockedVersion, which does not exist")
        }

        val rejections = mutableListOf<String>()

        val compatible = candidates.filter { version ->
            var reason: String? = null

            val match = provides.satisfies(version.depends) { reason = it }

            logger.debug("AssetService::pickAssetVersion constraints ${if (match) "" else "don't "}match for asset {} version {}: {}", assetPath, version, reason)

            if (!match) {
                rejections += "version ${version.id}: $reason"
            }

            match
        }

        // maxWith keeps the first maximum
        val picked = compatible.maxWithOrNull(versionComparator) ?: return VersionPick.None(
            if (lockedVersion != null) {
                "Asset $assetPath is locked to version $lockedVersion, which is incompatible (${rejections.joinToString("; ")})"
            } else {
                "No compatible version of asset $assetPath (${rejections.joinToString("; ")})"
            }
        )

        return VersionPick.Picked(picked)
    }

    private fun isSameVersion(id: String, lockedVersion: String): Boolean {
        val scheme = detectVersioningScheme(listOf(AssetVersion(id))) ?: return false

        return try {
            scheme.compareRaw(id, lockedVersion) == 0
        } catch (_: Exception) {
            false  // the locked version has a different format, e.g. a semver lock for an int versioned asset
        }
    }

    override fun toString(): String = "AssetService{repos=$repos}"
}

private fun Exception.describe(): String = message ?: javaClass.simpleName

/** Why no result could be obtained, ordered by ascending priority. */
private enum class FailureKind {
    ASSET_NOT_FOUND,
    NO_COMPATIBLE_VERSION,
    LOCKED_VERSION_UNAVAILABLE,
    REPO_UNAVAILABLE,
}

private fun FailureKind.toFetchResult(problems: List<RepoProblem>): AssetFetchResult = when (this) {
    FailureKind.ASSET_NOT_FOUND -> AssetFetchResult.AssetNotFound
    FailureKind.NO_COMPATIBLE_VERSION -> AssetFetchResult.NoCompatibleVersionFound(problems)
    FailureKind.LOCKED_VERSION_UNAVAILABLE -> AssetFetchResult.LockedVersionUnavailable(problems)
    FailureKind.REPO_UNAVAILABLE -> AssetFetchResult.RepoUnavailable(problems)
}

private fun FailureKind.toResolveResult(problems: List<RepoProblem>): AssetResolveResult = when (this) {
    FailureKind.ASSET_NOT_FOUND -> AssetResolveResult.AssetNotFound
    FailureKind.NO_COMPATIBLE_VERSION -> AssetResolveResult.NoCompatibleVersionFound(problems)
    FailureKind.LOCKED_VERSION_UNAVAILABLE -> AssetResolveResult.LockedVersionUnavailable(problems)
    FailureKind.REPO_UNAVAILABLE -> AssetResolveResult.RepoUnavailable(problems)
}

private fun FailureKind.toListingResult(problems: List<RepoProblem>): AssetListingResult = when (this) {
    FailureKind.ASSET_NOT_FOUND -> AssetListingResult.AssetNotFound
    FailureKind.NO_COMPATIBLE_VERSION -> AssetListingResult.NoCompatibleVersionFound(problems)
    FailureKind.LOCKED_VERSION_UNAVAILABLE -> AssetListingResult.LockedVersionUnavailable(problems)
    FailureKind.REPO_UNAVAILABLE -> AssetListingResult.RepoUnavailable(problems)
}

/**
 * The most relevant failure among the results of all repositories.
 */
private fun failureKind(results: List<RepoResult<*>>): FailureKind =
    results.filterIsInstance<RepoResult.Failure>().maxOfOrNull { it.kind } ?: FailureKind.ASSET_NOT_FOUND

/** The result of a single repository. */
private sealed interface RepoResult<out T> {
    val problem: RepoProblem?

    data class Success<T>(val value: T) : RepoResult<T> {
        override val problem: RepoProblem? get() = null
    }

    /** @param problem `null` iff [kind] is [FailureKind.ASSET_NOT_FOUND]. */
    data class Failure(val kind: FailureKind, override val problem: RepoProblem?) : RepoResult<Nothing>
}

private sealed interface CandidatesResult {
    /** @param candidates Repositories providing the resolved version, in priority order. */
    data class Success(val candidates: List<ResolvedAsset>) : CandidatesResult
    data class Failure(val kind: FailureKind, val problems: List<RepoProblem>) : CandidatesResult
    data class InvalidPath(val reason: String) : CandidatesResult
}

private fun ResolvedAsset.toDescriptor() = AssetDescriptor(path = path, version = version.id, repoId = repo.id)

private sealed interface VersionPick {
    data class Picked(val version: AssetVersion) : VersionPick
    data class None(val reason: String) : VersionPick
}

private data class RepoListing(
    val listing: AssetListing,
    val repo: AssetRepo,
)
