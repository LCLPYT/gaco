package work.lclpnet.gaco.assetv2.config

import kotlinx.serialization.Serializable

@Serializable
data class AssetRepoConfig(
    val version: Int,
    val repositories: List<RepositoryConfig> = listOf(),
    val locks: List<AssetLock> = listOf(),
    val provides: Map<String, String> = mapOf(),
    val exclude: List<String> = listOf(),
)

@Serializable
data class RepositoryConfig(
    /** Used for repository-specific version locks and cache storage. */
    val id: String,
    /** A URI or a local file path */
    val uri: String,
    val auth: RepositoryAuth? = null,
    val cache: Boolean = true,
    val enabled: Boolean = true,
)

@Serializable
data class AssetLock(
    val asset: String,
    val version: String,
    /** The repository the lock applies to, or null to apply to all repositories. */
    val repo: String? = null,
)
