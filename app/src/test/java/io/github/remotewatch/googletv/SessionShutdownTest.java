package io.github.remotewatch.googletv;

import org.junit.Test;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public final class SessionShutdownTest {
    @Test public void asyncCloseInvalidatesAndUnblocksBeforeTransportFinishes() throws Exception {
        CountDownLatch startup = new CountDownLatch(1);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        SessionShutdown shutdown = new SessionShutdown(startup, () -> {
            calls.incrementAndGet();
            entered.countDown();
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException error) { Thread.currentThread().interrupt(); }
            finally { finished.countDown(); }
        });
        try {
            shutdown.closeAsync();
            assertTrue(shutdown.isClosed());
            assertEquals(0L, startup.getCount());
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            assertEquals(1L, finished.getCount());
            // Reader-finally and subsequent lifecycle transitions must not double-close.
            shutdown.close();
            shutdown.closeAsync();
            assertEquals(1, calls.get());
        } finally {
            release.countDown();
        }
        assertTrue(finished.await(2, TimeUnit.SECONDS));
        assertEquals(1, calls.get());
    }

    @Test public void synchronousFailureCleanupRemainsIdempotent() {
        CountDownLatch started = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        SessionShutdown shutdown = new SessionShutdown(started, calls::incrementAndGet);
        shutdown.close();
        shutdown.closeAsync();
        shutdown.close();
        assertTrue(shutdown.isClosed());
        assertEquals(0L, started.getCount());
        assertEquals(1, calls.get());
    }
}
