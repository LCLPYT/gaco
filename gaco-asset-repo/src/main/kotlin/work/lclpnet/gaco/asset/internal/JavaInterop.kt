package work.lclpnet.gaco.asset.internal

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import java.util.concurrent.CompletableFuture

/**
 * Run [block] in this scope and expose its result as a [CompletableFuture].
 *
 * Cancelling the future cancels the coroutine.
 * Unlike `kotlinx.coroutines.future.future`, a result that was produced but couldn't be delivered,
 * because the future was cancelled in the meantime, is passed to [onDropped], so that owned resources can be released.
 */
internal fun <T> CoroutineScope.ownedFuture(
    onDropped: (T) -> Unit = {},
    block: suspend CoroutineScope.() -> T,
): CompletableFuture<T> {
    val future = CompletableFuture<T>()

    // async instead of launch: failures stay in the deferred instead of reaching the uncaught exception handler
    val deferred = async {
        val result = block()

        if (!future.complete(result)) {
            onDropped(result)
        }

        result
    }

    deferred.invokeOnCompletion { err ->
        if (err != null) {
            future.completeExceptionally(err)
        }
    }

    future.whenComplete { _, _ ->
        if (future.isCancelled) {
            deferred.cancel()
        }
    }

    return future
}
