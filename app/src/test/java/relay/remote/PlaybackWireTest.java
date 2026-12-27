package relay.remote;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;

public class PlaybackWireTest {
    @Test public void estimateIsBoundedAndSpeedAware() {
        PlaybackWire.Snapshot value = new PlaybackWire.Snapshot("0123456789ABCDEF",
                PlaybackWire.State.PLAYING, 10000, 100000, 2000, true, true, new long[]{20000, 0});
        assertEquals(20000, value.estimate(5000));
        assertEquals(40000, value.remaining(5000));
        assertEquals(70000, value.estimate(60000));
        PlaybackWire.Snapshot paused = new PlaybackWire.Snapshot(value.session,
                PlaybackWire.State.PAUSED, 10000, 100000, 1000, false, true, null);
        assertEquals(10000, paused.estimate(50000));
        assertEquals(90000, paused.remaining(50000));
    }
    @Test public void framesAreBoundedAndSnapshotsRoundTrip() throws Exception {
        PlaybackWire.Snapshot value = new PlaybackWire.Snapshot("0123456789ABCDEF",
                PlaybackWire.State.BUFFERING, 100, -1, 1000, true, false, new long[]{5000,0,5000});
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        PlaybackWire.write(wire, value.encode());
        PlaybackWire.Snapshot decoded = PlaybackWire.snapshot(PlaybackWire.read(new ByteArrayInputStream(wire.toByteArray())));
        assertEquals(value.session, decoded.session);
        assertEquals(-1, decoded.remaining(1000));
        assertTrue(Arrays.equals(new long[]{0,5000}, decoded.chapters()));
        try { PlaybackWire.snapshot("RWP1 SNAP " + value.session + " PLAYING 0 1000 1000 1 1 600,100"); fail(); }
        catch(IOException expected) {}
        try { PlaybackWire.write(wire, "bad\ncommand"); fail(); }
        catch(IOException expected) {}
    }
    @Test public void commandsRequireTokenAndSession() {
        String token = PlaybackWire.randomHex(32);
        assertTrue(PlaybackWire.isToken(token));
        assertEquals("RWP1 STATE " + token, PlaybackWire.command("STATE", token, null, -1));
        assertEquals("RWP1 CHAPTER " + token + " 0123456789ABCDEF 20000",
                PlaybackWire.command("CHAPTER", token, "0123456789ABCDEF", 20000));
        try { PlaybackWire.command("PLAY", token, null, -1); fail(); }
        catch(IllegalArgumentException expected) {}
        try { PlaybackWire.command("OPEN", token, "0123456789ABCDEF", -1); fail(); }
        catch(IllegalArgumentException expected) {}
    }
}
