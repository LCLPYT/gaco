package work.lclpnet.gaco.assetv2

import java.io.InputStream

interface RepoTransport {

    /**
     * Open a file of the repository.
     * @param path A path relative to the repository root, see [repoPathError].
     * @return The file content, or `null` if the file does not exist.
     */
    suspend fun getFile(path: String): InputStream?
}