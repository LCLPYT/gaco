package work.lclpnet.gaco.asset.model

import kotlinx.serialization.Serializable

@Serializable
data class AssetVersion(
    val id: String,
    val depends: Map<String, String> = mapOf(),
)