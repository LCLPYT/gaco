package work.lclpnet.gaco.asset.internal.format

import kotlinx.serialization.Serializable

/**
 * Content of index.yml, representing an asset listing.
 */
@Serializable
internal data class AssetListing(
    val items: Set<AssetListingItem>,
)