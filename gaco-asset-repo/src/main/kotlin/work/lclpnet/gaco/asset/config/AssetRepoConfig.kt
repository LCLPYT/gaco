package work.lclpnet.gaco.asset.config

import kotlinx.serialization.Serializable

@Serializable
public data class AssetRepoConfig(
    val version: Int,
    val repositories: List<RepositoryConfig> = listOf(),
    val locks: List<AssetLock> = listOf(),
    val provides: Map<String, String> = mapOf(),
    val exclude: List<String> = listOf(),
)

@Serializable
public data class RepositoryConfig(
    /** Used for repository-specific version locks and cache storage. */
    val id: String,
    /** A URI or a local file path */
    val uri: String,
    val auth: RepositoryAuth? = null,
    val cache: Boolean = true,
    val enabled: Boolean = true,
)

@Serializable
public data class AssetLock(
    val asset: String,
    val version: String,
    /** The repository the lock applies to, or null to apply to all repositories. */
    val repo: String? = null,
)
