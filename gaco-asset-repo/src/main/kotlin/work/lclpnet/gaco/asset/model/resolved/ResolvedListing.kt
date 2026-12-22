package work.lclpnet.gaco.asset.model.resolved

/**
 * An asset listing from potentially multiple repos.
 * @param items The items, ordered by repository priority first, then by their order in the repository's `index.yml`.
 */
data class ResolvedListing(
    val items: List<ResolvedListingItem>,
)
