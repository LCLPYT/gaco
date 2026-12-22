package work.lclpnet.gaco.asset.internal

import kotlinx.coroutines.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletionException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds

class JavaInteropTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Test
    fun `completes with result`() {
        val future = scope.ownedFuture { 42 }

        assertEquals(42, future.get(5, TimeUnit.SECONDS))
    }

    @Test
    fun `completes exceptionally on failure`() {
        val future = scope.ownedFuture<Int> { throw IllegalStateException("boom") }

        val e = assertThrows<CompletionException> { future.join() }
        assertInstanceOf(IllegalStateException::class.java, e.cause)
        assertTrue(scope.isActive, "a failed call must not cancel the scope")
    }

    @Test
    fun `cancelling the future cancels the coroutine`() {
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)

        val future = scope.ownedFuture {
            try {
                started.countDown()
                awaitCancellation()
            } finally {
                cancelled.countDown()
            }
        }

        assertTrue(started.await(5, TimeUnit.SECONDS))
        future.cancel(true)

        assertTrue(cancelled.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun `result produced after cancellation is dropped`() {
        val started = CountDownLatch(1)
        val release = CompletableDeferred<Unit>()
        val dropped = CompletableDeferred<String>()

        val future = scope.ownedFuture(onDropped = { dropped.complete(it) }) {
            started.countDown()
            // ignore cancellation, as a blocking IO call would
            withContext(NonCancellable) { release.await() }
            "resource"
        }

        // cancelling before the block started would skip it entirely, so there would be nothing to drop
        assertTrue(started.await(5, TimeUnit.SECONDS))
        future.cancel(true)
        release.complete(Unit)

        assertEquals("resource", runBlocking { withTimeout(5000.milliseconds) { dropped.await() } })
        assertTrue(future.isCancelled)
    }

    @Test
    fun `cancelled scope completes future exceptionally`() {
        scope.cancel()

        val future = scope.ownedFuture { 42 }

        assertThrows<CancellationException> { future.get(5, TimeUnit.SECONDS) }
    }
}
