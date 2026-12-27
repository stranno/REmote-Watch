package io.github.remotewatch.googletv;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

/** Detach immediately, then close a potentially blocking transport exactly once. */
final class SessionShutdown {
    private final AtomicBoolean closed = new AtomicBoolean();
    private final CountDownLatch started;
    private final Runnable transportClose;

    SessionShutdown(CountDownLatch started, Runnable transportClose) {
        this.started = started;
        this.transportClose = transportClose;
    }

    boolean isClosed() { return closed.get(); }

    private boolean invalidate() {
        if (!closed.compareAndSet(false, true)) return false;
        started.countDown();
        return true;
    }

    void close() {
        if (invalidate()) transportClose.run();
    }

    void closeAsync() {
        if (!invalidate()) return;
        Thread closer = new Thread(transportClose, "GoogleTV-close");
        closer.setDaemon(true);
        closer.start();
    }
}
