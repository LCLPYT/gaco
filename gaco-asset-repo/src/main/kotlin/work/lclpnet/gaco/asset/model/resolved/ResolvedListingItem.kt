package work.lclpnet.gaco.asset.model.resolved

/**
 * An item of an [ResolvedListing].
 * @param item The listing item.
 * @param repoId The id of the repository whose listing provided the item.
 */
data class ResolvedListingItem(
    val item: ListingItem,
    val repoId: String,
)
