package work.lclpnet.gaco.asset.cache

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.Logger
import work.lclpnet.gaco.asset.internal.acquireOnIo
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.util.Properties
import kotlin.io.path.createParentDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.inputStream
import kotlin.io.path.isRegularFile
import kotlin.io.path.outputStream
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

/**
 * Local cache of a single asset repository.
 *
 * Files are keyed by their path relative to the repository root.
 * Files inside an asset version directory (any path segment starting with `@`) are immutable and never expire.
 * All other files (e.g. `asset.yml`) are expirable; their [CacheMetadata] is stored in a sidecar file.
 *
 * Layout:
 * - `<rootDir>/files/<path>`: cached file contents
 * - `<rootDir>/meta/<sha256(path)>.properties`: sidecar metadata of expirable files
 *
 * TODO: the cache has no locking, but its directory may be shared by multiple [RepoCache] instances, possibly in
 *  different processes (see `AssetServiceFactory.getSharedCacheDir`). 
 *  Possible fixes: store contents and metadata in a single atomically written file, keep a content hash in the
 *  metadata and verify it on lookup, use file locks, or deduplicate in-flight requests per path.
 */
public class RepoCache(
    rootDir: Path,
    public val logger: Logger,
    public val clock: Clock = Clock.systemUTC(),
    public val defaultMaxAge: Duration = 1.hours,
) {
    public val rootDir: Path = rootDir.toAbsolutePath().normalize()

    private val filesDir = this.rootDir.resolve("files")
    private val metaDir = this.rootDir.resolve("meta")

    /**
     * Look up a cached file.
     * @return The cache entry, or `null` if the file is not cached.
     * @throws IllegalArgumentException If the path is not a valid relative repository path.
     */
    public suspend fun lookup(path: String): RepoCacheEntry? = withContext(Dispatchers.IO) {
        val file = resolveFile(path)

        if (!file.isRegularFile()) return@withContext null

        if (isImmutable(path)) {
            return@withContext RepoCacheEntry(path, file, metadata = null, fresh = true)
        }

        val metadata = readMetadata(path)

        RepoCacheEntry(
            path,
            file,
            metadata,
            fresh = metadata != null && isFresh(metadata),
        )
    }

    /**
     * Store a file in the cache.
     * The cache takes ownership of [data] and always closes it, also if the coroutine is cancelled.
     */
    public suspend fun store(path: String, data: InputStream, cacheControl: CacheControl): RepoCacheStoreResult {
        // closed outside withContext, so that it is closed even if the IO block never runs due to cancellation
        return data.use {
            val file = resolveFile(path)

            withContext(Dispatchers.IO) {
                try {
                    if (isImmutable(path)) {
                        writeAtomically(file) { out ->
                            data.transferTo(out)
                        }

                        return@withContext RepoCacheStoreResult.Success(
                            RepoCacheEntry(path, file, null, fresh = true)
                        )
                    }

                    // remove the sidecar first, so that a crash in between never pairs new contents with old metadata
                    val metaFile = resolveMetaFile(path)
                    metaFile.deleteIfExists()

                    writeAtomically(file) { out ->
                        data.transferTo(out)
                    }

                    val metadata = CacheMetadata(
                        fetchedAt = clock.instant(),
                        etag = cacheControl.etag,
                        lastModified = cacheControl.lastModified,
                        maxAge = cacheControl.effectiveMaxAge,
                    )

                    writeMetadata(path, metadata)

                    RepoCacheStoreResult.Success(
                        RepoCacheEntry(path, file, metadata, isFresh(metadata))
                    )
                } catch (e: IOException) {
                    RepoCacheStoreResult.Error(e)
                }
            }
        }
    }

    /**
     * Mark an entry as re-validated, e.g. after a `304 Not Modified` response.
     * Validators and max age from [cacheControl] replace the stored ones, if present.
     */
    public suspend fun refresh(entry: RepoCacheEntry, cacheControl: CacheControl): RepoCacheEntry {
        if (isImmutable(entry.path)) return entry

        val old = entry.metadata

        val metadata = CacheMetadata(
            fetchedAt = clock.instant(),
            etag = cacheControl.etag ?: old?.etag,
            lastModified = cacheControl.lastModified ?: old?.lastModified,
            maxAge = cacheControl.effectiveMaxAge ?: old?.maxAge,
        )

        withContext(Dispatchers.IO) {
            writeMetadata(entry.path, metadata)
        }

        return entry.copy(metadata = metadata, fresh = isFresh(metadata))
    }

    /** Remove a file and its metadata from the cache. */
    public suspend fun remove(path: String) {
        val file = resolveFile(path)
        val metaFile = resolveMetaFile(path)

        withContext(Dispatchers.IO) {
            metaFile.deleteIfExists()
            file.deleteIfExists()
        }
    }

    private fun isFresh(metadata: CacheMetadata): Boolean {
        val maxAge = metadata.maxAge ?: defaultMaxAge
        val expiresAt = metadata.fetchedAt.plus(maxAge.toJavaDuration())

        return clock.instant().isBefore(expiresAt)
    }

    private fun resolveFile(path: String): Path {
        val segments = path.split('/')

        require(segments.none { it.isEmpty() || it == "." || it == ".." || '\\' in it || ':' in it }) {
            "Invalid repository path: '$path'"
        }

        val file = filesDir.resolve(path).normalize()

        require(file.startsWith(filesDir)) { "Repository path escapes cache directory: '$path'" }

        return file
    }

    private fun resolveMetaFile(path: String): Path {
        val digest = MessageDigest.getInstance("SHA-256").digest(path.toByteArray())
        val hex = digest.toHexString()

        return metaDir.resolve("$hex.properties")
    }

    private fun readMetadata(path: String): CacheMetadata? {
        val metaFile = resolveMetaFile(path)

        if (!metaFile.isRegularFile()) return null

        return try {
            val props = Properties()
            metaFile.inputStream().use(props::load)

            if (props.getProperty("path") != path) return null

            CacheMetadata(
                fetchedAt = Instant.parse(props.getProperty("fetchedAt") ?: return null),
                etag = props.getProperty("etag"),
                lastModified = props.getProperty("lastModified"),
                maxAge = props.getProperty("maxAge")?.toLong()?.seconds,
            )
        } catch (e: Exception) {
            logger.debug("Failed to read cache metadata of {}", path, e)
            null
        }
    }

    private fun writeMetadata(path: String, metadata: CacheMetadata) {
        val props = Properties()
        props.setProperty("path", path)
        props.setProperty("fetchedAt", metadata.fetchedAt.toString())
        metadata.etag?.let { props.setProperty("etag", it) }
        metadata.lastModified?.let { props.setProperty("lastModified", it) }
        metadata.maxAge?.let { props.setProperty("maxAge", it.inWholeSeconds.toString()) }

        val metaFile = resolveMetaFile(path)

        writeAtomically(metaFile) { out ->
            props.store(out, null)
        }
    }

    private fun isImmutable(path: String): Boolean = path.split('/').any { it.startsWith('@') }

    private fun writeAtomically(target: Path, block: (OutputStream) -> Unit) {
        target.createParentDirectories()

        val tmp = Files.createTempFile(target.parent, ".${target.fileName}.", ".tmp")

        try {
            tmp.outputStream().use(block)

            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            tmp.deleteIfExists()
        }
    }
}

/**
 * A cached file.
 * @param fresh Whether the entry can be served without re-validation, as of the lookup time.
 */
public data class RepoCacheEntry(
    val path: String,
    val file: Path,
    val metadata: CacheMetadata?,
    val fresh: Boolean,
) {
    /** Open the cached file. */
    public suspend fun open(): InputStream = acquireOnIo {
        file.inputStream()
    }
}

public data class CacheMetadata(
    val fetchedAt: Instant,
    val etag: String? = null,
    val lastModified: String? = null,
    /** `null` means the cache's default max age applies. */
    val maxAge: Duration? = null,
)

public sealed interface RepoCacheStoreResult {
    public data class Success(val entry: RepoCacheEntry) : RepoCacheStoreResult
    public data class Error(val error: Throwable) : RepoCacheStoreResult
}
