package io.github.remotewatch.firetv;

import android.net.Network;
import android.util.Xml;
import io.github.remotewatch.core.Diagnostics;
import io.github.remotewatch.core.SsdpReply;
import org.xmlpull.v1.XmlPullParser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/** Active DIAL discovery on the watch's Wi-Fi only. No subnet port scan or auto-trust. */
public final class FireTvDiscovery {
    private static final int MAX_RESULTS = 12;
    private static final String QUERY = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n"
            + "MAN: \"ssdp:discover\"\r\nMX: 1\r\nST: urn:dial-multiscreen-org:service:dial:1\r\n\r\n";
    private FireTvDiscovery() {}
    public static final class Candidate {
        public final String ip, name;
        public final boolean likelyFireTv;
        Candidate(String ip, String name, boolean likelyFireTv) {
            this.ip = ip; this.name = name; this.likelyFireTv = likelyFireTv;
        }
        public String label() { return (likelyFireTv ? "" : "DIAL · ") + name + "\n" + ip; }
    }
    public static List<Candidate> scan(WifiSession wifi) throws Exception {
        long start = Diagnostics.now();
        try {
            Network network = wifi.acquire();
            LinkedHashMap<String, SsdpReply> replies = new LinkedHashMap<>();
            byte[] query = QUERY.getBytes(StandardCharsets.US_ASCII);
            InetAddress multicast = InetAddress.getByName("239.255.255.250");
            try (DatagramSocket socket = new DatagramSocket()) {
                network.bindSocket(socket);
                long deadline = Diagnostics.now() + 3000;
                long next = 0;
                int sent = 0;
                byte[] buffer = new byte[8192];
                while (Diagnostics.now() < deadline && replies.size() < MAX_RESULTS) {
                    if (sent < 3 && Diagnostics.now() >= next) {
                        socket.send(new DatagramPacket(query, query.length, multicast, 1900));
                        sent++;
                        next = Diagnostics.now() + 500;
                    }
                    socket.setSoTimeout(200);
                    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                    try {
                        socket.receive(packet);
                        SsdpReply reply = SsdpReply.parse(packet.getAddress().getHostAddress(),
                                new String(buffer, 0, packet.getLength(), StandardCharsets.US_ASCII));
                        if (reply != null) replies.putIfAbsent(reply.ip, reply);
                    } catch (SocketTimeoutException ignored) {}
                }
            }
            List<Candidate> result = new ArrayList<>();
            long descriptorsUntil = Diagnostics.now() + 6000;
            for (SsdpReply reply : replies.values()) {
                Candidate candidate = new Candidate(reply.ip, "Unknown device", false);
                if (Diagnostics.now() < descriptorsUntil) {
                    try { candidate = describe(network, reply, descriptorsUntil); }
                    catch (Exception ignored) { Diagnostics.event("SSDP_DESCRIPTOR", "UNAVAILABLE", -1); }
                }
                result.add(candidate);
            }
            result.sort(Comparator.comparing((Candidate c) -> !c.likelyFireTv));
            Diagnostics.event("SSDP", "RESULTS=" + result.size(), Diagnostics.now() - start);
            return result;
        } catch (Exception error) {
            Diagnostics.failure("SSDP", error, start);
            throw error;
        }
    }
    private static Candidate describe(Network network, SsdpReply reply, long deadline) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) network.openConnection(reply.location.toURL(), Proxy.NO_PROXY);
        conn.setInstanceFollowRedirects(false);
        conn.setUseCaches(false);
        conn.setConnectTimeout(700);
        conn.setReadTimeout(700);
        byte[] body;
        try {
            if (conn.getResponseCode() != 200) throw new java.io.IOException();
            try (InputStream in = conn.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[1024];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (Diagnostics.now() >= deadline || out.size() + n > 32768) throw new java.io.IOException();
                    out.write(buffer, 0, n);
                }
                body = out.toByteArray();
            }
        } finally { conn.disconnect(); }
        XmlPullParser xml = Xml.newPullParser();
        xml.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
        xml.setInput(new ByteArrayInputStream(body), null);
        String name = "", manufacturer = "", model = "";
        for (int event = xml.nextToken(); event != XmlPullParser.END_DOCUMENT; event = xml.nextToken()) {
            if (event == XmlPullParser.DOCDECL) throw new java.io.IOException("DTD not accepted");
            if (event != XmlPullParser.START_TAG) continue;
            String tag = xml.getName();
            if ("friendlyName".equals(tag)) name = xml.nextText();
            else if ("manufacturer".equals(tag)) manufacturer = xml.nextText();
            else if ("modelName".equals(tag) || "modelDescription".equals(tag)) model += " " + xml.nextText();
        }
        String all = (name + " " + manufacturer + " " + model).toLowerCase(Locale.ROOT);
        boolean likely = all.contains("fire tv") || all.contains("firetv") || all.contains("amazon");
        name = name.replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").trim();
        if (name.length() > 60) name = name.substring(0, 60);
        return new Candidate(reply.ip, name.isEmpty() ? "Unknown device" : name, likely);
    }
}
