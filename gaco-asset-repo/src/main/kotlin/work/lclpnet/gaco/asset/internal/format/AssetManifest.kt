package work.lclpnet.gaco.asset.internal.format

import kotlinx.serialization.Serializable

/**
 * Content of `asset.yml`, describing the available versions of an asset.
 */
@Serializable
internal data class AssetManifest(
    val versions: List<AssetVersion>
)
