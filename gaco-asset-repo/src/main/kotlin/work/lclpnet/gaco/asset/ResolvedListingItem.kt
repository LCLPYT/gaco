package work.lclpnet.gaco.asset

/**
 * An item of an [ResolvedListing].
 * @param item The listing item.
 * @param repoId The id of the repository whose listing provided the item.
 */
public data class ResolvedListingItem(
    val item: ListingItem,
    val repoId: String,
)
