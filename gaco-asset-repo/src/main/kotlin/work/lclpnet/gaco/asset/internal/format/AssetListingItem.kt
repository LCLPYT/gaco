package work.lclpnet.gaco.asset.internal.format

import com.charleskorn.kaml.YamlNode
import kotlinx.serialization.Serializable
import work.lclpnet.gaco.asset.ListingItem

@Serializable
internal data class AssetListingItem(
    val asset: String,
    val properties: Map<String, YamlNode> = mapOf(),
)
internal fun AssetListingItem.toListingItem(): ListingItem = ListingItem(
    asset = asset,
    properties = properties.mapValues { [_, node] -> node.toKotlin() },
)
