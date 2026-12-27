package io.github.remotewatch.core;

import org.junit.Test;
import static org.junit.Assert.*;

public final class RemoteUiLogicTest {
    @Test public void sectorsAndHub() {
        assertEquals(RemoteKey.OK, DialGeometry.hit(0, 0, 100));
        assertEquals(RemoteKey.UP, DialGeometry.hit(0, -70, 100));
        assertEquals(RemoteKey.DOWN, DialGeometry.hit(0, 70, 100));
        assertEquals(RemoteKey.RIGHT, DialGeometry.hit(70, 0, 100));
        assertEquals(RemoteKey.LEFT, DialGeometry.hit(-70, 0, 100));
        assertEquals(RemoteKey.HOME, DialGeometry.hit(50, -50, 100));
        assertEquals(RemoteKey.BACK, DialGeometry.hit(-50, 50, 100));
        assertNull(DialGeometry.hit(120, 0, 100));
        assertNull(DialGeometry.hit(0, 0, 0));
    }
    @Test public void preserveSystemEdgesAndRejectDiagonals() {
        assertTrue(CardSwipe.interior(100, 100, 200, 200, 24, true));
        assertFalse("screen edge", CardSwipe.interior(12, 100, 200, 200, 24, true));
        assertFalse("round rim", CardSwipe.interior(30, 30, 200, 200, 24, true));
        assertEquals(CardSwipe.Direction.UP, CardSwipe.direction(8, -50, 36, true));
        assertEquals(CardSwipe.Direction.LEFT, CardSwipe.direction(-50, 8, 36, true));
        assertNull(CardSwipe.direction(40, 40, 36, true));
        assertNull(CardSwipe.direction(10, -60, 36, false));
        assertNull(CardSwipe.direction(10, 0, 36, true));
    }
    @Test public void rotaryDetentsAreSignedAndBounded() {
        RotarySteps queue = new RotarySteps();
        queue.add(.5f);
        assertEquals(0, queue.take());
        queue.add(.5f);
        assertEquals(1, queue.take());
        queue.add(30);
        queue.add(30);
        for (int i = 0; i < RotarySteps.MAX_PENDING; i++) assertEquals(1, queue.take());
        assertEquals(0, queue.take());
        queue.add(2);
        queue.add(-3);
        assertEquals(-1, queue.take());
        assertEquals(0, queue.take());
        queue.add(-4);
        queue.clear();
        assertEquals(0, queue.take());
    }
    @Test public void validateAndMapExplicitAppTargets() {
        assertTrue(AppShortcut.packageId("relay.app"));
        assertTrue(AppShortcut.packageId("org.xbmc.kodi"));
        assertFalse("path injection", AppShortcut.packageId("com.foo/evil"));
        assertFalse("query injection", AppShortcut.packageId("com.foo?x=y"));
        assertFalse("no Fire links", AppShortcut.validTarget("https://example.com/tv", false));
        assertTrue(AppShortcut.validTarget("https://example.com/tv", true));
        assertFalse("file scheme", AppShortcut.validTarget("file:///data/local", true));
        assertFalse("intent scheme", AppShortcut.validTarget("intent:#Intent;end", true));
        assertEquals("market://launch?id=relay.app", AppShortcut.googleLink("relay.app"));
        assertEquals("https://example.com/tv", AppShortcut.googleLink("https://example.com/tv"));
    }
}
