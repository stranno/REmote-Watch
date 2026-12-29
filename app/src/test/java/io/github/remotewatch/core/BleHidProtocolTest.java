package io.github.remotewatch.core;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Arrays;

public class BleHidProtocolTest {
    @Test public void advertisesStandardHidUuidAndTestIdentity() {
        assertEquals("00001812-0000-1000-8000-00805f9b34fb", BleHidProtocol.HID_SERVICE.toString());
        assertArrayEquals(new byte[]{1, (byte)0xff, (byte)0xff,0,0,0,1}, BleHidProtocol.pnpId());
        assertArrayEquals(new byte[]{0x11,1,0,0}, BleHidProtocol.hidInfo());
        assertArrayEquals(new byte[]{0,1}, BleHidProtocol.reportReference());
        assertArrayEquals(new byte[]{0,0,8,0,0}, BleHidProtocol.neutral());
    }

    @Test public void mtuBoundedReadBlobReconstructsTheDescriptor() {
        byte[] map = BleHidProtocol.reportMap();
        java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
        int offset = 0;
        while (offset < map.length) {
            byte[] chunk = BleHidProtocol.readChunk(map, offset, 23);
            assertTrue(chunk.length <= 22);
            data.write(chunk, 0, chunk.length);
            offset += chunk.length;
        }
        assertArrayEquals(map, data.toByteArray());
        assertArrayEquals(new byte[0], BleHidProtocol.readChunk(map, map.length, 23));
        assertNull(BleHidProtocol.readChunk(map, map.length + 1, 23));
        assertNull(BleHidProtocol.readChunk(map, -1, 23));
        assertArrayEquals(Arrays.copyOfRange(map, 1, map.length), BleHidProtocol.readChunk(map, 1, 256));
    }

    @Test public void acceptsOnlyNotifyCccAndValidSuspendCommands() {
        assertTrue(BleHidProtocol.validCcc(new byte[]{0,0}));
        assertTrue(BleHidProtocol.validCcc(new byte[]{1,0}));
        assertFalse(BleHidProtocol.validCcc(new byte[]{2,0}));
        assertFalse(BleHidProtocol.validCcc(new byte[]{1,1}));
        assertFalse(BleHidProtocol.validCcc(new byte[]{1}));
        assertFalse(BleHidProtocol.validCcc(null));
        assertTrue(BleHidProtocol.validControl(new byte[]{0}));
        assertTrue(BleHidProtocol.validControl(new byte[]{1}));
        assertFalse(BleHidProtocol.validControl(new byte[]{2}));
        assertFalse(BleHidProtocol.validControl(new byte[]{1,0}));
    }

    @Test public void gamepadPressDoesNotModifyRelease() {
        assertArrayEquals(new byte[]{0,0,0,0,0}, BleHidProtocol.press(RemoteKey.UP));
        assertArrayEquals(new byte[]{0,0,8,1,0}, BleHidProtocol.press(RemoteKey.OK));
        assertArrayEquals(new byte[]{0,0,8,2,0}, BleHidProtocol.press(RemoteKey.BACK));
        assertArrayEquals(new byte[]{0,0,8,0,2}, BleHidProtocol.press(RemoteKey.MENU));
        assertArrayEquals(new byte[]{0,0,8,0,0}, BleHidProtocol.neutral());
        assertThrows(IllegalArgumentException.class, () -> BleHidProtocol.press(RemoteKey.HOME));
    }
}
