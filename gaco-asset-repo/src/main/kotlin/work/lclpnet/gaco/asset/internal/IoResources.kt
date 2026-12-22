package work.lclpnet.gaco.asset.internal

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable

/**
 * Acquire a resource with [block] on [Dispatchers.IO], without leaking it on cancellation.
 *
 * Due to the prompt cancellation guarantee of [withContext], the result of [block] is discarded if the calling
 * coroutine is cancelled while [block] runs.
 * In that case, [release] is called with the acquired resource.
 */
internal suspend fun <T> acquireOnIo(release: (T) -> Unit, block: () -> T): T {
    var acquired: Any? = NOT_ACQUIRED

    try {
        return withContext(Dispatchers.IO) {
            block().also { acquired = it }
        }
    } catch (e: Throwable) {
        if (acquired !== NOT_ACQUIRED) {
            @Suppress("UNCHECKED_CAST")
            releaseQuietly(acquired as T, release, e)
        }

        throw e
    }
}

/** See [acquireOnIo]. */
internal suspend fun <T : Closeable?> acquireOnIo(block: () -> T): T = acquireOnIo({ it?.close() }, block)

/** Release [resource], adding any failure as suppressed exception to [cause]. */
internal fun <T> releaseQuietly(resource: T, release: (T) -> Unit, cause: Throwable) {
    try {
        release(resource)
    } catch (e: Throwable) {
        cause.addSuppressed(e)
    }
}

private val NOT_ACQUIRED = Any()
