package relay.remote;

import java.io.IOException;
import java.util.Collections;
import org.junit.Test;
import static org.junit.Assert.*;
import static relay.remote.TrackWire.Kind.*;

public class TrackWireTest {
    private static final String SESSION = "0123456789ABCDEF", REV = "FFFFFFFFFFFFFFFF";
    private static final String TOKEN = "A".repeat(64);

    @Test public void subtitleOffIsExplicitAndCannotDisableAudio() {
        assertEquals("RWP1 SELECT " + TOKEN + " " + SESSION + " TEXT " + REV + " 0",
                TrackWire.request(TOKEN, SESSION, TEXT, REV, 0, true));
        assertThrows(IllegalArgumentException.class, () -> TrackWire.request(TOKEN, SESSION, AUDIO, REV, 0, true));
        assertThrows(IllegalArgumentException.class, () -> TrackWire.request(TOKEN, SESSION, AUDIO, "-", 1, true));
    }

    @Test public void distinguishesLegacyRelayAndStaleMenu() {
        assertThrows(TrackWire.Unsupported.class,
                () -> TrackWire.parse("RWP1 ERR BUSY", SESSION, AUDIO, "-", 0));
        assertThrows(TrackWire.Stale.class,
                () -> TrackWire.checkError(PlaybackWire.fields("RWP1 ERR STALE")));
        assertThrows(IOException.class,
                () -> TrackWire.parse("RWP1 ERR AUTH", SESSION, TEXT, "-", 0));
    }

    @Test public void boundedPagesPreserveLanguageSelectionAndRoles() throws Exception {
        var row = new TrackWire.Row("zh-Hant-TW", "SRT", 0, TrackWire.FORCED, true);
        var list = Collections.nCopies(TrackWire.LIMIT, row);
        int count = 0;
        for (int i = 0; i < list.size(); i += TrackWire.PAGE) {
            String encoded = TrackWire.encode(SESSION, TEXT, REV, i, list);
            assertTrue(encoded.length() <= PlaybackWire.MAX_LINE);
            var page = TrackWire.parse(encoded, SESSION, TEXT, i == 0 ? "-" : REV, i);
            count += page.rows().size();
            assertEquals(row, page.rows().get(0));
        }
        assertEquals(list.size(), count);
        String next = TrackWire.encode(SESSION, TEXT, REV, TrackWire.PAGE, list);
        assertThrows(IOException.class, () -> TrackWire.parse(next, SESSION, TEXT, SESSION, TrackWire.PAGE));
        assertThrows(IOException.class, () -> TrackWire.parse(next, SESSION, AUDIO, REV, TrackWire.PAGE));
        assertThrows(IOException.class, () -> TrackWire.parse(next, REV, TEXT, REV, TrackWire.PAGE));
    }
}
