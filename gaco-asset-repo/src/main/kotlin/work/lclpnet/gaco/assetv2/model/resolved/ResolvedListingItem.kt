package work.lclpnet.gaco.assetv2.model.resolved

import work.lclpnet.gaco.assetv2.AssetRepo

data class ResolvedListingItem(
    val item: ListingItem,
    val repo: AssetRepo,
)
