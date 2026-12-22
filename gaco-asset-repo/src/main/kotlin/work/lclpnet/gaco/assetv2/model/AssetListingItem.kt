package work.lclpnet.gaco.assetv2.model

import com.charleskorn.kaml.YamlNode
import kotlinx.serialization.Serializable
import work.lclpnet.gaco.assetv2.model.resolved.ListingItem
import work.lclpnet.gaco.assetv2.util.toKotlin

@Serializable
data class AssetListingItem(
    val asset: String,
    val properties: Map<String, YamlNode> = mapOf(),
)
internal fun AssetListingItem.toListingItem(): ListingItem = ListingItem(
    asset = asset,
    properties = properties.mapValues { [_, node] -> node.toKotlin() },
)
