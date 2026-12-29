package io.github.remotewatch.core;

import java.net.URI;
import java.util.Locale;

/** Untrusted DIAL reply: descriptor URLs must point back to the private IPv4 sender. */
public final class SsdpReply {
    public final String ip;
    public final URI location;
    private SsdpReply(String ip, URI location) { this.ip = ip; this.location = location; }
    public static SsdpReply parse(String ip, String payload) {
        if (!Protocol.privateIpv4(ip) || payload == null || payload.length() > 8192) return null;
        String[] lines = payload.split("\\r?\\n");
        if (lines.length == 0 || !lines[0].matches("HTTP/1\\.[01] 200(?: .*)?")) return null;
        String st = "", url = null;
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].isEmpty()) break;
            int colon = lines[i].indexOf(':');
            if (colon < 1) continue;
            String name = lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = lines[i].substring(colon + 1).trim();
            if (name.equals("st")) st = value;
            if (name.equals("location")) {
                if (url != null && !url.equals(value)) return null;
                url = value;
            }
        }
        if (!st.equalsIgnoreCase("urn:dial-multiscreen-org:service:dial:1")) return null;
        try {
            URI uri = URI.create(url);
            if (!"http".equalsIgnoreCase(uri.getScheme()) || !ip.equals(uri.getHost())
                    || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                    || uri.getPort() > 65535 || uri.getPort() == 0) return null;
            return new SsdpReply(ip, uri);
        } catch (RuntimeException invalid) { return null; }
    }
}
