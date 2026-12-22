package work.lclpnet.gaco.asset.model.resolved

import work.lclpnet.gaco.asset.AssetRepo

data class ResolvedListingItem(
    val item: ListingItem,
    val repo: AssetRepo,
)
