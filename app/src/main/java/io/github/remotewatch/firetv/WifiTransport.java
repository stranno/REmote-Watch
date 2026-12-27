package io.github.remotewatch.firetv;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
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
    private final ConnectivityManager connectivity;
    private String cachedPin;
    private SSLSocketFactory cachedFactory;

    WifiTransport(Context context) {
        connectivity = context.getSystemService(ConnectivityManager.class);
    }

    private Network wifi() throws IOException {
        for (Network network : connectivity.getAllNetworks()) {
            NetworkCapabilities caps = connectivity.getNetworkCapabilities(network);
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return network;
        }
        throw new IOException("No Wi-Fi connection. Enable Wi-Fi on the watch.");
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

    /** First-use certificate inspection ONLY. No PIN, HTTP request or token transmitted. */
    String inspect(String ip) throws Exception {
        if (!Protocol.privateIpv4(ip)) throw new IOException("Use a private IPv4 address.");
        X509Certificate[] captured = new X509Certificate[1];
        try (Socket base = wifi().getSocketFactory().createSocket()) {
            base.connect(new InetSocketAddress(ip, 8080), TIMEOUT);
            base.setSoTimeout(TIMEOUT);
            SSLContext context = tls(trust(null, captured));
            try (SSLSocket probe = (SSLSocket) context.getSocketFactory().createSocket(base, ip, 8080, true)) {
                probe.setSoTimeout(TIMEOUT);
                probe.startHandshake();
                if (captured[0] == null) throw new IOException("No certificate received.");
                return fingerprint(captured[0]);
            }
        }
    }

    String request(String ip, String pin, String method, String path, String token, String body) throws Exception {
        if (!Protocol.privateIpv4(ip) || pin == null || !pin.matches("[A-F0-9]{64}"))
            throw new IOException("Invalid device or certificate pin.");
        HttpsURLConnection conn = (HttpsURLConnection) wifi().openConnection(new URL("https://" + ip + ":8080" + path));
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
                try (java.io.OutputStream out = conn.getOutputStream()) { out.write(bytes); }
            }
            int code = conn.getResponseCode();
            if (code == 401 || code == 403) throw new IOException("Not authorized (HTTP " + code + "). Check PIN or pair again.");
            if (code < 200 || code >= 300) throw new IOException("Fire TV HTTP " + code);
            try (InputStream in = conn.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[2048];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (out.size() + n > MAX_RESPONSE) throw new IOException("Response too large.");
                    out.write(buffer, 0, n);
                }
                return new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
            }
        } finally {
            conn.disconnect();
        }
    }
}
