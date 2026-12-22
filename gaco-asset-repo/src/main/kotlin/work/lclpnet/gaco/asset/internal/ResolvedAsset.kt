package work.lclpnet.gaco.asset.internal

import work.lclpnet.gaco.asset.AssetRepo
import work.lclpnet.gaco.asset.internal.format.AssetVersion

internal data class ResolvedAsset(
    val path: String,
    val version: AssetVersion,
    val repo: AssetRepo,
) {
    fun filePath(file: String): String {
        return buildFilePath(path, version.id, file)
    }

    companion object {
        @JvmStatic
        fun buildFilePath(assetPath: String, version: String, file: String): String {
            return "$assetPath/@$version/$file"
        }
    }
}