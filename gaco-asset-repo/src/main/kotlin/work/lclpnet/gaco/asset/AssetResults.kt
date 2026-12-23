package work.lclpnet.gaco.asset

import java.io.InputStream

/**
 * Reason why a repository could not provide an asset.
 * @param repoId The id of the repository.
 * @param message A human-readable description of the problem.
 */
public data class RepoProblem(
    val repoId: String,
    val message: String,
)

public sealed interface AssetFetchResult {

    /**
     * @param data The file content. The receiver owns the stream and must close it.
     * @param asset The asset version the file belongs to and the repository it was fetched from.
     * Pass it to [AssetService.get] to fetch further files of the same asset version.
     */
    public data class Success(
        val data: InputStream,
        val asset: AssetDescriptor,
    ) : AssetFetchResult

    public data object AssetNotFound : AssetFetchResult

    /** Only when fetching by [AssetDescriptor]: the repository has the asset, but not the requested version. */
    public data object VersionNotFound : AssetFetchResult

    /** Only when fetching by [AssetDescriptor]: the service has no repository with the given id. */
    public data class RepoNotFound(val repoId: String) : AssetFetchResult

    /**
     * The asset exists, but no version satisfies its constraints in any repository.
     * @param problems The reasons per repository.
     */
    public data class NoCompatibleVersionFound(val problems: List<RepoProblem>) : AssetFetchResult

    /** The resolved asset version does not contain the requested file. */
    public data object FileNotFound : AssetFetchResult

    /**
     * The asset is locked to a version that doesn't exist or doesn't satisfy its constraints in any repository.
     * @param problems The reasons per repository.
     */
    public data class LockedVersionUnavailable(val problems: List<RepoProblem>) : AssetFetchResult

    /**
     * A repository failed (e.g. it is unreachable or serves malformed files) and no other repository could provide the asset.
     * @param problems The reasons per repository.
     */
    public data class RepoUnavailable(val problems: List<RepoProblem>) : AssetFetchResult

    /** The asset path, version or file path is invalid, e.g. it contains `..` or a reserved name. */
    public data class InvalidPath(val reason: String) : AssetFetchResult
}

public sealed interface AssetResolveResult {

    /** @param asset The resolved asset version and the repository providing it with the highest priority. */
    public data class Success(val asset: AssetDescriptor) : AssetResolveResult

    /** No repository has the asset. */
    public data object AssetNotFound : AssetResolveResult

    /**
     * The asset exists, but no version satisfies its constraints in any repository.
     * @param problems The reasons per repository.
     */
    public data class NoCompatibleVersionFound(val problems: List<RepoProblem>) : AssetResolveResult

    /**
     * The asset is locked to a version that doesn't exist or doesn't satisfy its constraints in any repository.
     * @param problems The reasons per repository.
     */
    public data class LockedVersionUnavailable(val problems: List<RepoProblem>) : AssetResolveResult

    /**
     * A repository failed (e.g. it is unreachable or serves a malformed `asset.yml`) and no other repository could
     * provide the asset.
     * @param problems The reasons per repository.
     */
    public data class RepoUnavailable(val problems: List<RepoProblem>) : AssetResolveResult

    /** The asset path is invalid, e.g. it contains `..` or a reserved name. */
    public data class InvalidPath(val reason: String) : AssetResolveResult
}

public sealed interface AssetListingResult {

    /**
     * At least one repository provided the listing.
     * @param listing The merged listing.
     * @param problems Repositories whose listing could not be merged, e.g. because they failed or their locked listing
     * version is unavailable.
     * Repositories that simply don't have the listing are not included.
     */
    public data class Success(
        val listing: ResolvedListing,
        val problems: List<RepoProblem> = listOf(),
    ) : AssetListingResult

    /** No repository has the listing asset. */
    public data object AssetNotFound : AssetListingResult

    /**
     * The listing asset exists, but no version satisfies its constraints in any repository.
     * @param problems The reasons per repository.
     */
    public data class NoCompatibleVersionFound(val problems: List<RepoProblem>) : AssetListingResult

    /**
     * The listing is locked to a version that doesn't exist or doesn't satisfy its constraints in any repository.
     * @param problems The reasons per repository.
     */
    public data class LockedVersionUnavailable(val problems: List<RepoProblem>) : AssetListingResult

    /**
     * A repository failed (e.g. it is unreachable, or serves a malformed or missing `index.yml`) and no other repository
     * could provide the listing.
     * @param problems The reasons per repository.
     */
    public data class RepoUnavailable(val problems: List<RepoProblem>) : AssetListingResult

    /** The asset path is invalid, e.g. it contains `..` or a reserved name. */
    public data class InvalidPath(val reason: String) : AssetListingResult
}
