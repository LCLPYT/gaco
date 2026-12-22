package work.lclpnet.gaco.asset

import java.io.InputStream

/**
 * Transport of a single asset repository.
 * Implementations must be safe to use from multiple coroutines concurrently.
 */
public interface RepoTransport : AutoCloseable {

    /**
     * Open a file of the repository.
     *
     * Callers must only pass paths that are valid according to [work.lclpnet.gaco.asset.internal.repoPathError].
     * Implementations may still reject invalid paths with an [IllegalArgumentException].
     *
     * @param path A path relative to the repository root, e.g. `maps/spleef/arena/@1/map.json`.
     * @return The file content, or `null` if the file does not exist. The caller owns the stream and must close it.
     * @throws java.io.IOException If the file exists, or might exist, but can't be fetched, e.g. due to network issues.
     * @throws IllegalStateException If the transport is closed.
     */
    public suspend fun getFile(path: String): InputStream?

    /**
     * Release the resources of this transport.
     * Afterward, [getFile] fails.
     * Streams that were already returned by [getFile] must remain readable.
     */
    override fun close() {}
}
