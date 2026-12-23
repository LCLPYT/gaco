package work.lclpnet.gaco.asset

/**
 * Identifies an exact version of an asset in a specific repository.
 *
 * Obtained from [AssetService.resolve] or [AssetFetchResult.Success.asset], and can be passed to
 * [AssetService.get] to fetch further files of the same asset version, without resolving the version again.
 *
 * @param path The asset path, e.g. `maps/spleef/arena`.
 * @param version The id of the asset version, e.g. `2` or `1.1.0`.
 * @param repoId The id of the repository providing the asset version.
 */
public data class AssetDescriptor(
    val path: String,
    val version: String,
    val repoId: String,
)
