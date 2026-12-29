package io.github.remotewatch.core;

import io.github.remotewatch.firetv.FireTvBackend;
import io.github.remotewatch.googletv.GoogleTvBackend;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import static org.junit.Assert.*;

public class CommandGuardTest {
    @Test public void resumeDoesNotRevivePendingInput() throws Exception {
        AtomicLong epoch = new AtomicLong(5);
        long issued = epoch.get();
        CommandGuard old = () -> epoch.get() == issued;
        old.check();
        epoch.incrementAndGet(); // screen off during setup
        epoch.incrementAndGet(); // new foreground session
        assertThrows(IOException.class, old::check);
    }

    private void checkCancelled(RemoteBackend remote) {
        // No network is supplied. Expired commands must stop before Wi-Fi acquisition.
        CommandGuard expired = () -> false;
        assertThrows(IOException.class, () -> remote.press(RemoteKey.OK, expired));
        assertThrows(IOException.class, () -> remote.launchApp("org.xbmc.kodi", expired));
    }

    @Test public void fireCancelsBeforeWifi() {
        checkCancelled(new FireTvBackend(null,
                new FireTvBackend.Device("192.168.1.5", "A".repeat(64), "test")));
    }

    @Test public void googleCancelsBeforeWifi() {
        checkCancelled(new GoogleTvBackend(null, null));
    }
}
