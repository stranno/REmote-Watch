package io.github.remotewatch.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class SsdpReplyTest {
    private static String reply(String location) {
        return "HTTP/1.1 200 OK\r\nsT: urn:dial-multiscreen-org:service:dial:1\r\n"
                + "Location: " + location + "\r\n\r\n";
    }

    @Test public void acceptsLocalDescriptorFromSender() {
        SsdpReply r = SsdpReply.parse("192.168.1.136", reply("http://192.168.1.136:8009/ssdp/device-desc.xml"));
        assertNotNull(r);
        assertEquals("192.168.1.136", r.ip);
        assertEquals(8009, r.location.getPort());
    }

    @Test public void rejectsUntrustedDescriptorLocations() {
        String[] invalid = {
                "http://192.168.1.137:8009/device.xml",
                "http://example.org/device.xml",
                "http://user@192.168.1.136/device.xml",
                "file:///etc/passwd",
                "http://192.168.1.136:99999/device.xml",
                "http://192.168.1.136/device.xml#fragment",
                "https://192.168.1.136/device.xml"
        };
        for (String url : invalid) assertNull(url, SsdpReply.parse("192.168.1.136", reply(url)));
        assertNull(SsdpReply.parse("8.8.8.8", reply("http://8.8.8.8/test")));
        assertNull(SsdpReply.parse("192.168.1.136", "HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.136/\r\n"));
        assertNull(SsdpReply.parse("192.168.1.136", reply("http://192.168.1.136/").replace("200 OK", "404 Not Found")));
    }

    @Test public void ignoresBodyAndRejectsConflictingLocations() {
        String ip = "192.168.1.136";
        String url = "http://" + ip + "/a";
        String header = reply(url);
        assertEquals("/a", SsdpReply.parse(ip, header + "Location: " + url + "b").location.getPath());
        assertNull(SsdpReply.parse(ip, header.replace("Location:", "Location: " + url + "b\r\nLocation:")));
    }
}
