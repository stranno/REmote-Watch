package io.github.remotewatch.firetv;

import android.net.Network;
import io.github.remotewatch.core.CommandGuard;
import io.github.remotewatch.core.Diagnostics;
import android.os.SystemClock;
import io.github.remotewatch.core.Protocol;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URL;

/**
 * Fire TV's HTTPS remote service may not be listening until its local DIAL
 * endpoint is activated. Probe the port on cold/idle use, then wake once if
 * needed. This is separate from authentication: never send a token or PIN here.
 */
final class DialWake {
    private static final int REMOTE_PORT = 8080;
    private static final int PROBE_MS = 1000;
    private static final int DIAL_MS = 3000;
    private static final long WAIT_MS = 8000L;
    private static final long FRESH_MS = 10000L;

    private Network lastNetwork;
    private String lastIp;
    private long lastReady;
    private boolean forceWake;

    private boolean probe(Network network, String ip, int timeout) {
        try (Socket socket = network.getSocketFactory().createSocket()) {
            socket.connect(new InetSocketAddress(ip, REMOTE_PORT), timeout);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private void activate(Network network, String ip) throws IOException {
        // Only this fixed, credential-free, private-LAN DIAL endpoint is HTTP.
        if (!Protocol.privateIpv4(ip)) throw new IOException("Private IPv4 required for DIAL.");
        HttpURLConnection conn;
        int code;
        try {
            conn = (HttpURLConnection) network.openConnection(
                    new URL("http://" + ip + ":8009/apps/FireTVRemote"), Proxy.NO_PROXY);
            try {
                conn.setConnectTimeout(DIAL_MS);
                conn.setReadTimeout(DIAL_MS);
                conn.setUseCaches(false);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestMethod("POST");
                // No body, X-Api-Key, client token, PIN, or redirect. The response
                // status is enough; some DIAL servers don't delimit their body.
                code = conn.getResponseCode();
            } finally {
                conn.disconnect();
            }
        } catch (IOException error) {
            throw new IOException("DIAL port 8009 unreachable. Check TV IP / Wi-Fi.", error);
        }
        if (code < 200 || code >= 300) {
            throw new IOException("DIAL wake failed (HTTP " + code + ").");
        }
    }

    /** Called only by the remote worker, not by the UI or a polling service. */
    void ensureReady(Network network, String ip) throws Exception {
        ensureReady(network, ip, CommandGuard.UNRESTRICTED);
    }

    void ensureReady(Network network, String ip, CommandGuard guard) throws Exception {
        if (!Protocol.privateIpv4(ip)) throw new IOException("Private IPv4 required.");
        long now = SystemClock.elapsedRealtime();
        if (!forceWake && network.equals(lastNetwork) && ip.equals(lastIp)
                && now - lastReady < FRESH_MS) return;
        long started = Diagnostics.now();
        if (!forceWake && probe(network, ip, PROBE_MS)) {
            Diagnostics.event("TCP_8080", "READY", Diagnostics.now() - started);
            noteSuccess(network, ip);
            return;
        }

        // Reproduces the PC diagnostic: DIAL POST -> wait for TCP 8080.
        lastNetwork = null;
        guard.check();
        long activation = Diagnostics.now();
        try {
            activate(network, ip);
            Diagnostics.event("DIAL_8009", "ACCEPTED", Diagnostics.now() - activation);
        } catch (IOException error) {
            Diagnostics.failure("DIAL_8009", error, activation);
            throw error;
        }
        long deadline = SystemClock.elapsedRealtime() + WAIT_MS;
        while (true) {
            guard.check();
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0) break;
            if (probe(network, ip, (int) Math.min(PROBE_MS, remaining))) {
                Diagnostics.event("TCP_8080", "READY_AFTER_DIAL", Diagnostics.now() - started);
                noteSuccess(network, ip);
                return;
            }
            remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining > 0) Thread.sleep(Math.min(350L, remaining));
        }
        Diagnostics.event("TCP_8080", "TIMEOUT", Diagnostics.now() - started);
        throw new IOException("DIAL accepted, but TV port 8080 did not open.");
    }

    void noteSuccess(Network network, String ip) {
        lastNetwork = network;
        lastIp = ip;
        lastReady = SystemClock.elapsedRealtime();
        forceWake = false;
    }

    /**
     * If a command failed during I/O, the next explicit user operation may
     * need DIAL even when the TCP listener is still present. Never replay a
     * POST automatically: the television might have processed it already.
     */
    void noteFailure(Exception error) {
        lastNetwork = null;
        if (error instanceof SocketException || error instanceof SocketTimeoutException) forceWake = true;
    }
}
