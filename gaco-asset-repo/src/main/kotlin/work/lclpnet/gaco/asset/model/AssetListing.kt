package work.lclpnet.gaco.asset.model

import kotlinx.serialization.Serializable

/**
 * Content of index.yml, representing an asset listing.
 */
@Serializable
data class AssetListing(
    val items: Set<AssetListingItem>,
)