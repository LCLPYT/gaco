package work.lclpnet.gaco.assetv2

import java.io.InputStream

/**
 * Transport of a single asset repository.
 */
interface RepoTransport : AutoCloseable {

    /**
     * Open a file of the repository.
     * @param path A path relative to the repository root, see [work.lclpnet.gaco.assetv2.util.repoPathError].
     * @return The file content, or `null` if the file does not exist.
     */
    suspend fun getFile(path: String): InputStream?

    override fun close() {}
}
