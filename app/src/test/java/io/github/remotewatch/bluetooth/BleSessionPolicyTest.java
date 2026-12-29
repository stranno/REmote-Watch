package io.github.remotewatch.bluetooth;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class BleSessionPolicyTest {
    @Test public void activeRemoteSurvivesMinuteLongWristSleep() {
        assertEquals(600_000L, BleSessionPolicy.backgroundMillis(true, true, true));
    }

    @Test public void incompleteSessionsOnlyGetPairingGrace() {
        for (int mask = 0; mask < 7; mask++) {
            assertEquals(30_000L, BleSessionPolicy.backgroundMillis(
                    (mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0));
        }
    }
}
