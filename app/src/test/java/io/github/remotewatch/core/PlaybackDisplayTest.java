package io.github.remotewatch.core;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class PlaybackDisplayTest {
    @Test public void fitsShortAndLongMedia() {
        assertEquals("—", PlaybackDisplay.time(-1));
        assertEquals("00:00", PlaybackDisplay.time(0));
        assertEquals("59:59", PlaybackDisplay.time(3599999));
        assertEquals("1:00:00", PlaybackDisplay.time(3600000));
        assertEquals("11:10:01", PlaybackDisplay.time(40201000));
    }

    @Test public void unknownDurationHidesArcAndOverrunStopsAtEnd() {
        assertEquals(-1, PlaybackDisplay.progress(0, -1));
        assertEquals(-1, PlaybackDisplay.progress(20, 0));
        assertEquals(0, PlaybackDisplay.progress(0, 100));
        assertEquals(333, PlaybackDisplay.progress(1, 3));
        assertEquals(1000, PlaybackDisplay.progress(110, 100));
    }
}
