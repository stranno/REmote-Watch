package io.github.remotewatch.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class OngoingLeaseTest {
    @Test public void remoteExpiresAndOnlyTouchRenews() {
        OngoingLease lease = new OngoingLease();
        assertEquals(0, lease.timeout(0, 15));
        lease.touch(1000);
        assertEquals(900_000, lease.timeout(1000, 15));
        assertEquals(1, lease.timeout(900_999, 15));
        assertEquals(0, lease.timeout(901_000, 15));
        lease.touch(902_000);
        assertEquals(60_000, lease.timeout(902_000, 1));
    }

    @Test public void playbackDeadlineCountsDownWithoutRefreshing() {
        OngoingLease lease = new OngoingLease();
        lease.touch(1000);
        lease.observe(2000, true, 3_600_000);
        assertEquals(3_900_000, lease.timeout(2000, 15));
        lease.touch(62_000);
        assertEquals(3_840_000, lease.timeout(62_000, 15));
        assertEquals(3_540_000, lease.playbackRemaining(62_000));
        assertEquals(0, lease.timeout(3_902_000, 15));
        lease.touch(3_902_000);
        assertEquals(900_000, lease.timeout(3_902_000, 15));
    }

    @Test public void pausedOrUnknownDoesNotRenewIdleDeadline() {
        OngoingLease lease = new OngoingLease();
        lease.touch(1000);
        lease.observe(10_000, true, 20_000);
        lease.observe(60_000, false, 10_000);
        assertEquals(841_000, lease.timeout(60_000, 15));
        lease.observe(1_000_000, true, -1);
        assertEquals(0, lease.timeout(1_000_000, 15));
    }

    @Test public void longPlaybackIsBoundedAndOtherDeviceClearsEstimate() {
        OngoingLease lease = new OngoingLease();
        lease.touch(1000);
        lease.observe(1000, true, Long.MAX_VALUE / 2);
        assertEquals(86_400_000, lease.timeout(1000, 15));
        lease.clearPlayback();
        assertEquals(-1, lease.playbackRemaining(1000));
        assertEquals(900_000, lease.timeout(1000, -42));
    }
}
