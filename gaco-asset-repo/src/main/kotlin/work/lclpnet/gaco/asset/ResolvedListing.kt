package work.lclpnet.gaco.asset

/**
 * An asset listing from potentially multiple repos.
 * @param items The items, ordered by repository priority first, then by their order in the repository's `index.yml`.
 */
public data class ResolvedListing(
    val items: List<ResolvedListingItem>,
)
