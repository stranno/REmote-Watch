package io.github.remotewatch.firetv;

import android.net.Network;
import io.github.remotewatch.core.CommandGuard;
import io.github.remotewatch.core.Diagnostics;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.Socket;
import java.net.URL;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Locale;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import io.github.remotewatch.core.Protocol;

/** Local Wi-Fi only: do not route Fire TV control through LTE or a phone proxy. */
final class WifiTransport {
    private static final int TIMEOUT = 4000;
    private static final int MAX_RESPONSE = 65536;
    private final WifiSession session;
    private final DialWake dial = new DialWake();
    private String cachedPin;
    private SSLSocketFactory cachedFactory;

    WifiTransport(WifiSession session) {
        this.session = session;
    }

    static String fingerprint(X509Certificate certificate) throws CertificateException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded());
            StringBuilder result = new StringBuilder(64);
            for (byte b : digest) result.append(String.format(Locale.ROOT, "%02X", b & 255));
            return result.toString();
        } catch (Exception e) {
            throw new CertificateException("Unable to fingerprint certificate", e);
        }
    }

    private static X509TrustManager trust(String expected, X509Certificate[] captured) {
        return new X509TrustManager() {
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType)
                    throws CertificateException { throw new CertificateException("No client certificates"); }
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType)
                    throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException("Missing certificate");
                if (expected != null && !expected.equals(fingerprint(chain[0]))) {
                    throw new CertificateException("Fire TV certificate changed; verify IP and pair again.");
                }
                if (captured != null) captured[0] = chain[0];
            }
        };
    }

    private static SSLContext tls(X509TrustManager manager) throws Exception {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[]{manager}, new SecureRandom());
        return context;
    }

    private synchronized SSLSocketFactory pinnedFactory(String pin) throws Exception {
        if (!pin.equals(cachedPin) || cachedFactory == null) {
            cachedFactory = tls(trust(pin, null)).getSocketFactory();
            cachedPin = pin;
        }
        return cachedFactory;
    }

    /** First-use certificate inspection. May activate DIAL; no PIN or token transmitted. */
    String inspect(String ip) throws Exception {
        if (!Protocol.privateIpv4(ip)) throw new IOException("Use a private IPv4 address.");
        Network network = session.acquire();
        dial.ensureReady(network, ip);
        try {
            return inspectReady(network, ip);
        } catch (SocketException | SocketTimeoutException first) {
            // Certificate inspection sends no HTTP request or credential, so a
            // single retry after activation cannot duplicate a remote action.
            dial.noteFailure(first);
            dial.ensureReady(network, ip);
            return inspectReady(network, ip);
        }
    }

    private String inspectReady(Network network, String ip) throws Exception {
        X509Certificate[] captured = new X509Certificate[1];
        try (Socket base = network.getSocketFactory().createSocket()) {
            base.connect(new InetSocketAddress(ip, 8080), TIMEOUT);
            base.setSoTimeout(TIMEOUT);
            SSLContext context = tls(trust(null, captured));
            try (SSLSocket probe = (SSLSocket) context.getSocketFactory().createSocket(base, ip, 8080, true)) {
                probe.setSoTimeout(TIMEOUT);
                long started = Diagnostics.now();
                try {
                    probe.startHandshake();
                    Diagnostics.event("TLS_INSPECT", "OK", Diagnostics.now() - started);
                } catch (Exception error) {
                    Diagnostics.failure("TLS_INSPECT", error, started);
                    throw error;
                }
                if (captured[0] == null) throw new IOException("No certificate received.");
                return fingerprint(captured[0]);
            }
        }
    }

    String request(String ip, String pin, String method, String path, String token, String body) throws Exception {
        return request(ip, pin, method, path, token, body, MAX_RESPONSE);
    }

    String request(String ip, String pin, String method, String path, String token, String body,
                   int maxResponse) throws Exception {
        return request(ip, pin, method, path, token, body, maxResponse, CommandGuard.UNRESTRICTED);
    }

    void command(CommandGuard guard, String ip, String pin, String path, String token) throws Exception {
        request(ip, pin, "POST", path, token, null, MAX_RESPONSE, guard);
    }

    private String request(String ip, String pin, String method, String path, String token, String body,
                           int maxResponse, CommandGuard guard) throws Exception {
        guard.check();
        if (!Protocol.privateIpv4(ip) || pin == null || !pin.matches("[A-F0-9]{64}"))
            throw new IOException("Invalid device or certificate pin.");
        Network network = session.acquire();
        guard.check();
        dial.ensureReady(network, ip, guard);
        guard.check();
        long started = Diagnostics.now();
        try {
            String result = requestReady(network, ip, pin, method, path, token, body, maxResponse, guard);
            dial.noteSuccess(network, ip);
            Diagnostics.event("HTTPS", "OK", Diagnostics.now() - started);
            return result;
        } catch (Exception error) {
            Diagnostics.failure("HTTPS", error, started);
            dial.noteFailure(error);
            throw error;
        }
    }

    private String requestReady(Network network, String ip, String pin, String method, String path,
                                String token, String body, int maxResponse, CommandGuard guard) throws Exception {
        HttpsURLConnection conn = (HttpsURLConnection) network.openConnection(
                new URL("https://" + ip + ":8080" + path), Proxy.NO_PROXY);
        conn.setSSLSocketFactory(pinnedFactory(pin));
        // Identity is the exact certificate approved at pairing, not its DNS name.
        conn.setHostnameVerifier((hostname, session) -> {
            try {
                return hostname.equals(ip) && pin.equals(fingerprint((X509Certificate) session.getPeerCertificates()[0]));
            } catch (CertificateException | SSLPeerUnverifiedException e) {
                return false;
            }
        });
        conn.setConnectTimeout(TIMEOUT);
        conn.setReadTimeout(TIMEOUT);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod(method);
        conn.setRequestProperty("X-Api-Key", "0987654321");
        conn.setRequestProperty("Content-Type", "application/json");
        if (token != null) conn.setRequestProperty("X-Client-Token", token);
        try {
            if ("POST".equals(method)) {
                byte[] bytes = body == null ? new byte[0] : body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(bytes.length);
                guard.check();
                try (java.io.OutputStream out = conn.getOutputStream()) { out.write(bytes); }
            }
            int code = conn.getResponseCode();
            if (code == 401 || code == 403) throw new IOException("Not authorized (HTTP " + code + "). Check PIN or pair again.");
            if (code < 200 || code >= 300) throw new IOException("Fire TV HTTP " + code);
            try (InputStream in = conn.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[2048];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (out.size() + n > maxResponse) throw new IOException("Response too large.");
                    out.write(buffer, 0, n);
                }
                return new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
            }
        } finally {
            conn.disconnect();
        }
    }
}
