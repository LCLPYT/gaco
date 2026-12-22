package work.lclpnet.gaco.asset.internal

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.Closeable
import java.util.concurrent.CountDownLatch

class IoResourcesTest {

    @Test
    fun acquireOnIo_success_notClosed() = runBlocking {
        val resource = TrackingCloseable()

        assertSame(resource, acquireOnIo { resource })
        assertFalse(resource.closed)
    }

    @Test
    fun acquireOnIo_cancelledWhileAcquiring_closesResource() = runBlocking {
        val resource = TrackingCloseable()
        val entered = CountDownLatch(1)
        val proceed = CountDownLatch(1)

        val job = launch(Dispatchers.Default) {
            acquireOnIo {
                entered.countDown()
                proceed.await()
                resource
            }

            fail("acquireOnIo should throw on cancellation")
        }

        entered.await()
        job.cancel()
        proceed.countDown()
        job.join()

        assertTrue(job.isCancelled)
        assertTrue(resource.closed)
    }

    @Test
    fun acquireOnIo_blockThrows_nothingReleased() = runBlocking {
        var released = false

        assertThrows(IllegalStateException::class.java) {
            runBlocking { acquireOnIo<Any>({ released = true }) { error("fail") } }
        }

        assertFalse(released)
    }

    private class TrackingCloseable : Closeable {
        @Volatile
        var closed = false

        override fun close() {
            closed = true
        }
    }
}
