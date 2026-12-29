package io.github.remotewatch.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class MediaRemoteReportTest {
    @Test public void consumerOnlyReportHasNoReportIdOrKeyboard() {
        byte[] descriptor=HidReports.descriptor(HidReports.Mode.MEDIA_REMOTE);
        assertEquals(0x0c,descriptor[1]&255);
        for(byte b:descriptor) assertNotEquals(0x85,b&255);
        for(RemoteKey key:RemoteKey.values()) {
            HidReports.Report r=HidReports.forKey(HidReports.Mode.MEDIA_REMOTE,true,key);
            assertEquals(0,r.id);
            assertEquals(2,r.press.length);
            assertArrayEquals(new byte[2],r.release());
        }
        assertNull(HidReports.neutralInput(HidReports.Mode.MEDIA_REMOTE,false,0));
        assertNull(HidReports.neutralInput(HidReports.Mode.MEDIA_REMOTE,true,1));
    }
    @Test public void mapsConsumerNavigationAndMedia() {
        assertArrayEquals(new byte[]{0x42,0},HidReports.forKey(HidReports.Mode.MEDIA_REMOTE,true,RemoteKey.UP).press);
        assertArrayEquals(new byte[]{0x41,0},HidReports.forKey(HidReports.Mode.MEDIA_REMOTE,true,RemoteKey.OK).press);
        assertArrayEquals(new byte[]{(byte)0xcd,0},HidReports.forKey(HidReports.Mode.MEDIA_REMOTE,true,RemoteKey.PLAY_PAUSE).press);
        assertArrayEquals(new byte[]{(byte)0xe9,0},HidReports.forKey(HidReports.Mode.MEDIA_REMOTE,true,RemoteKey.VOLUME_UP).press);
    }
}
