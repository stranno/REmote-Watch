package io.github.remotewatch.firetv;

import org.junit.Test;
import static org.junit.Assert.*;
import io.github.remotewatch.firetv.DeviceStore.*;

public class DeviceIdentityTest {
    private Device tv(String ip, String fingerprint) {
        return new Device(java.util.UUID.randomUUID().toString(), Kind.GOOGLE_TV, "TV", ip, fingerprint.repeat(64), "");
    }

    @Test public void addressDoesNotEstablishIdentity() {
        Device previous = tv("192.168.1.3", "A");
        assertTrue(previous.sameIdentity(tv("192.168.1.4", "A")));
        assertFalse(previous.sameIdentity(tv("192.168.1.3", "B")));
        assertFalse(previous.sameIdentity(null));
    }
}
