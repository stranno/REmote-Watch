package io.github.remotewatch.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class HidReportsTest {
    @Test public void allKeysHaveMatchingReleaseReports() {
        for (RemoteKey key : RemoteKey.values()) {
            HidReports.Report report = HidReports.forKey(key);
            assertEquals(report.id == HidReports.KEYBOARD ? 8 : 2, report.press.length);
            assertArrayEquals(new byte[report.press.length], report.release());
        }
    }

    @Test public void standardKeyboardAndConsumerUsage() {
        assertArrayEquals(new byte[]{0,0,0x52,0,0,0,0,0}, HidReports.forKey(RemoteKey.UP).press);
        assertArrayEquals(new byte[]{0,0,0x28,0,0,0,0,0}, HidReports.forKey(RemoteKey.OK).press);
        assertArrayEquals(new byte[]{0x24,0x02}, HidReports.forKey(RemoteKey.BACK).press);
        assertArrayEquals(new byte[]{(byte)0xE9,0}, HidReports.forKey(RemoteKey.VOLUME_UP).press);
        byte[] descriptor = HidReports.descriptor();
        assertTrue(descriptor.length > 50);
        assertEquals((byte)0xC0, descriptor[descriptor.length - 1]);
    }
}
