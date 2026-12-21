package work.lclpnet.gaco.assetv2

import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import com.charleskorn.kaml.decodeFromStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.Logger
import work.lclpnet.gaco.assetv2.model.Asset
import java.io.InputStream

class AssetRepo(
    val id: String,
    val transport: RepoTransport,
    val logger: Logger,
) : AutoCloseable {

    suspend fun getAsset(path: String): Asset? {
        val path = path.removeSuffix("/")

        logger.debug("{}::getAsset {}", this, path)

        return withContext(Dispatchers.IO) {
            transport.getFile("$path/asset.yml")?.use {
                REPO_YAML.decodeFromStream<Asset>(it)
            }
        }
    }

    /** @return The file content, or `null` if the file does not exist. */
    suspend fun getFile(path: String): InputStream? {
        logger.debug("{}::getFile {}", this, path)

        return transport.getFile(path)
    }

    override fun close() {
        transport.close()
    }

    override fun toString(): String {
        return "AssetRepo{id=$id, $transport}"
    }

    companion object {
        internal val REPO_YAML = Yaml(configuration = YamlConfiguration(strictMode = false))
    }
}
