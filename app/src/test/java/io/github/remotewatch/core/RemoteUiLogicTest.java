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
    @Test public void gesturesOnlyRecognizeThreeInteriorDirections() {
        assertEquals(CardSwipe.Direction.LEFT, CardSwipe.direction(-50, 0, 36));
        assertEquals(CardSwipe.Direction.UP, CardSwipe.direction(0, -50, 36));
        assertEquals(CardSwipe.Direction.DOWN, CardSwipe.direction(0, 50, 36));
        assertNull(CardSwipe.direction(50, 0, 36));
        assertNull(CardSwipe.direction(400, 5, 36));
        assertNull(CardSwipe.direction(-35, 0, 36));
        assertNull(CardSwipe.direction(50, 50, 36));
        assertTrue(CardSwipe.deliberate(-50, 0, 36));
        assertTrue(CardSwipe.interior(100, 100, 200, 200, 24, true));
        assertFalse("screen edge", CardSwipe.interior(5, 100, 200, 200, 24, true));
        assertFalse("round rim", CardSwipe.interior(25, 25, 200, 200, 24, true));
        assertTrue(CardSwipe.interior(25, 25, 200, 200, 24, false));
    }
    @Test public void gesturesKeepDefaultsAndPermitIndependentRemapping() {
        assertEquals(CardSwipe.Binding.LEFT, CardSwipe.binding(true, CardSwipe.Direction.LEFT));
        assertEquals(CardSwipe.Binding.UP, CardSwipe.binding(true, CardSwipe.Direction.UP));
        assertEquals(CardSwipe.Binding.DOWN, CardSwipe.binding(true, CardSwipe.Direction.DOWN));
        assertEquals(CardSwipe.Binding.CARD_LEFT, CardSwipe.binding(false, CardSwipe.Direction.LEFT));
        assertNull(CardSwipe.binding(false, CardSwipe.Direction.UP));
        assertNull(CardSwipe.binding(false, CardSwipe.Direction.DOWN));
        assertNull(CardSwipe.binding(true, null));
        assertEquals(CardSwipe.Destination.MEDIA, CardSwipe.Binding.LEFT.target(null));
        assertEquals(CardSwipe.Destination.SETTINGS, CardSwipe.Binding.UP.target(null));
        assertEquals(CardSwipe.Destination.DEVICES, CardSwipe.Binding.DOWN.target(null));
        assertEquals(CardSwipe.Destination.REMOTE, CardSwipe.Binding.CARD_LEFT.target(null));
        assertEquals(CardSwipe.Destination.MEDIA, CardSwipe.Binding.LEFT.target("unknown"));
        for (CardSwipe.Binding binding : CardSwipe.Binding.values()) {
            for (CardSwipe.Destination destination : CardSwipe.Destination.values()) {
                assertEquals(destination, binding.effectiveTarget(true, destination.name()));
                assertEquals(CardSwipe.Destination.DISABLED, binding.effectiveTarget(false, destination.name()));
            }
        }
        assertEquals("gesture.RIGHT", CardSwipe.Binding.LEFT.previousPreferenceKey());
        assertEquals("gesture.CARD_RIGHT", CardSwipe.Binding.CARD_LEFT.previousPreferenceKey());
        assertEquals(4, java.util.Arrays.stream(CardSwipe.Binding.values())
                .map(CardSwipe.Binding::preferenceKey).distinct().count());
    }
    @Test public void relayRoutingIsExplicitAndPreservesDirectLinks() {
        assertEquals("org.xbmc.kodi", AppShortcut.launchTarget("org.xbmc.kodi", false));
        assertEquals("relay://launch?id=org.xbmc.kodi", AppShortcut.launchTarget("org.xbmc.kodi", true));
        assertEquals("relay://open", AppShortcut.launchTarget("relay.app", true));
        assertEquals("relay.app", AppShortcut.launchTarget("relay.app", false));
        assertEquals("netflix://", AppShortcut.launchTarget("netflix://", true));
        assertEquals("relay://launch?id=org.xbmc.kodi", AppShortcut.googleLink(
                AppShortcut.launchTarget("org.xbmc.kodi", true)));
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
        assertTrue(AppShortcut.validTarget("netflix://", true));
        assertTrue(AppShortcut.validTarget("vnd.youtube://", true));
        assertFalse("empty HTTP", AppShortcut.validTarget("http://", true));
        assertFalse("empty file scheme", AppShortcut.validTarget("file://", true));
        assertFalse("empty intent scheme", AppShortcut.validTarget("intent://", true));
        assertEquals("https://play.google.com/apps/launch?id=relay.app", AppShortcut.googleLink("relay.app"));
        assertEquals("netflix://", AppShortcut.googleLink("netflix://"));
        assertEquals("market://launch?id=relay.app", AppShortcut.googleLink("market://launch?id=relay.app"));
        assertEquals("https://example.com/tv", AppShortcut.googleLink("https://example.com/tv"));
    }

    @Test public void webShortcutsRequireAHost() {
        for (String invalid : new String[]{"https:example.com", "http:/watch", "https:///no-host"})
            assertFalse(invalid, AppShortcut.validTarget(invalid, true));
        assertTrue(AppShortcut.validTarget("https://example.org/tv?q=1", true));
        assertTrue(AppShortcut.validTarget("netflix://", true));
    }
}
