package work.lclpnet.gaco.assetv2

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.Logger
import java.io.InputStream
import java.net.URI
import java.nio.file.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.inputStream
import kotlin.io.path.isReadable
import kotlin.io.path.outputStream
import kotlin.time.Duration

class RepoCache(
    val rootDir: Path,
    val logger: Logger,
)

suspend fun RepoCache.store(
    uri: URI,
    data: InputStream,
    cacheControl: CacheControl,
): RepoCacheStoreResult {
    val path = uri.path
    val filename = path.split("/").last()

    if (filename == "asset.yml") {
        return storeExpirable(uri, data, cacheControl)
    }

    return storeImmutable(uri, data)
}

private suspend fun RepoCache.storeImmutable(uri: URI, data: InputStream): RepoCacheStoreResult {
    val local = getCachedPath(uri)

    // TODO error handling?
    withContext(Dispatchers.IO) {
        local.createParentDirectories()
        local.outputStream().use {
            data.transferTo(it)
        }
    }

    return RepoCacheStoreResult.Success(local.inputStream())
}

private suspend fun RepoCache.storeExpirable(
    uri: URI,
    data: InputStream,
    cacheControl: CacheControl,
): RepoCacheStoreResult {
    val local = getCachedPath(uri)

    // TODO error handling?
    withContext(Dispatchers.IO) {
        local.createParentDirectories()
        local.outputStream().use {
            data.transferTo(it)
        }
    }

    // TODO store sidecar file
    return RepoCacheStoreResult.Success(local.inputStream())
}

private fun RepoCache.getCachedPath(uri: URI): Path {
    // TODO sanitization or encoding of uri path? or just uri.rawPath?
    return rootDir.resolve(uri.path.toString())
}

suspend fun RepoCache.openCachedStream(uri: URI): RepoCacheStreamResult {
    val local = getCachedPath(uri)

    val exists = withContext(Dispatchers.IO) {
        local.isReadable()
    }

    return if (exists) {
        // TODO error handling?
        val data = withContext(Dispatchers.IO) {
            local.inputStream()
        }

        RepoCacheStreamResult.Hit(data)
    } else {
        RepoCacheStreamResult.Miss
    }
}

sealed interface RepoCacheStreamResult {
    data class Hit(val stream: InputStream) : RepoCacheStreamResult
    object Miss : RepoCacheStreamResult
}

sealed interface RepoCacheStoreResult {
    data class Success(val stream: InputStream) : RepoCacheStoreResult
    data class Error(val error: Throwable) : RepoCacheStoreResult
}

data class CacheControl(
    val maxAge: Duration? = null,
    val etag: String? = null,
)