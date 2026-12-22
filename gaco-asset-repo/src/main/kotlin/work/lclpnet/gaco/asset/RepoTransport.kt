package work.lclpnet.gaco.asset

import java.io.InputStream

/**
 * Transport of a single asset repository.
 */
interface RepoTransport : AutoCloseable {

    /**
     * Open a file of the repository.
     * @param path A path relative to the repository root, see [work.lclpnet.gaco.asset.util.repoPathError].
     * @return The file content, or `null` if the file does not exist.
     */
    suspend fun getFile(path: String): InputStream?

    override fun close() {}
}
