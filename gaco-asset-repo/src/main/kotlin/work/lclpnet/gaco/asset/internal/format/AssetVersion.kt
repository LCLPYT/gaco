package work.lclpnet.gaco.asset.internal.format

import kotlinx.serialization.Serializable

@Serializable
internal data class AssetVersion(
    val id: String,
    val depends: Map<String, String> = mapOf(),
)