package work.lclpnet.gaco.asset

import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import com.charleskorn.kaml.decodeFromStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.Logger
import work.lclpnet.gaco.asset.model.AssetManifest
import java.io.InputStream

/**
 * A single asset repository.
 *
 * @param id The repository id, used for identification in [AssetService], for example.
 * @param transport The transport used to access the repository. The repository takes ownership of it.
 */
class AssetRepo(
    val id: String,
    internal val transport: RepoTransport,
    private val logger: Logger,
) : AutoCloseable {

    /**
     * Fetch the `asset.yml` of an asset.
     * @param path A valid asset path, see [work.lclpnet.gaco.asset.util.assetPathError].
     * @return The parsed manifest, or `null` if the asset does not exist in this repository.
     * @throws java.io.IOException If the repository fails to provide the file.
     * @throws kotlinx.serialization.SerializationException If the manifest is malformed.
     */
    suspend fun getManifest(path: String): AssetManifest? {
        val path = path.removeSuffix("/")

        logger.debug("{}::getManifest {}", this, path)

        return withContext(Dispatchers.IO) {
            transport.getFile("$path/asset.yml")?.use {
                REPO_YAML.decodeFromStream<AssetManifest>(it)
            }
        }
    }

    /**
     * Open a file of the repository, see [RepoTransport.getFile].
     * @return The file content, or `null` if the file does not exist. The caller owns the stream and must close it.
     */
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
