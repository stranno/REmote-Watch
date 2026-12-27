package io.github.remotewatch.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class ProtocolTest {
    @Test public void acceptsLanAddresses() {
        assertTrue(Protocol.privateIpv4("192.168.1.40"));
        assertTrue(Protocol.privateIpv4("172.16.0.2"));
        assertTrue(Protocol.privateIpv4("172.31.255.9"));
        assertTrue(Protocol.privateIpv4("10.2.3.4"));
    }
    @Test public void rejectsPublicMalformedAndAmbiguousAddresses() {
        for (String invalid : new String[]{null, "", "localhost", "127.0.0.1", "8.8.8.8", "192.168.1.256",
                "192.168.01.4", "172.32.0.2", "192.168.1.1:8080", "192.168.1.1/path", "1.2.3.4.5"}) {
            assertFalse(String.valueOf(invalid), Protocol.privateIpv4(invalid));
        }
    }
    @Test public void canonicalizesFourNumericFields() {
        assertEquals("192.168.1.136", Protocol.privateIpv4FromOctets("192","168","1","136"));
        assertEquals("192.168.1.136", Protocol.privateIpv4FromOctets("192","168","001","136"));
        assertEquals("10.2.3.4", Protocol.privateIpv4FromOctets("10","2","3","4"));
        assertNull(Protocol.privateIpv4FromOctets("192","168","1","256"));
        assertNull(Protocol.privateIpv4FromOctets("192","168","1",""));
        assertNull(Protocol.privateIpv4FromOctets("8","8","8","8"));
        assertNull(Protocol.privateIpv4FromOctets("192","168","1","1.2"));
    }
    @Test public void mapsNavigationAndMedia() {
        assertEquals("/v1/FireTV?action=dpad_up", Protocol.fireTvPath(RemoteKey.UP));
        assertEquals("/v1/FireTV?action=select", Protocol.fireTvPath(RemoteKey.OK));
        assertEquals("/v1/FireTV?action=home", Protocol.fireTvPath(RemoteKey.HOME));
        assertEquals("/v1/media?action=play", Protocol.fireTvPath(RemoteKey.PLAY_PAUSE));
        assertEquals("/v1/FireTV?action=volume_down", Protocol.fireTvPath(RemoteKey.VOLUME_DOWN));
    }
    @Test public void everyKeyHasMapping() {
        for (RemoteKey key : RemoteKey.values()) assertTrue(Protocol.fireTvPath(key).startsWith("/v1/"));
    }
}
