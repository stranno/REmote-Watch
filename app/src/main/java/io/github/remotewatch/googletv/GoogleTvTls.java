package io.github.remotewatch.googletv;

import android.net.Network;
import io.github.remotewatch.core.Protocol;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Locale;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** The TV uses a self-signed identity. Pairing proves its RSA key using the
 * on-screen code; subsequent remote sessions pin that exact public key. */
final class GoogleTvTls {
    private GoogleTvTls() {}
    static String fingerprint(X509Certificate certificate) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(certificate.getPublicKey().getEncoded());
        StringBuilder text = new StringBuilder(64);
        for (byte b : hash) text.append(String.format(Locale.ROOT, "%02X", b & 255));
        return text.toString();
    }
    static SSLSocket connect(Network network, String ip, int port, GoogleTvIdentity identity,
                             String pin) throws Exception {
        if (!Protocol.privateIpv4(ip) || (port != 6466 && port != 6467))
            throw new IOException("Use a private IPv4 address.");
        X509TrustManager trust = new X509TrustManager() {
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                throw new CertificateException("Client trust unavailable.");
            }
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                try {
                    if (chain == null || chain.length == 0 || !(chain[0].getPublicKey() instanceof java.security.interfaces.RSAPublicKey)
                            || (pin != null && !pin.equals(fingerprint(chain[0]))))
                        throw new CertificateException("Google TV identity changed.");
                } catch (CertificateException e) { throw e; }
                catch (Exception e) { throw new CertificateException(e); }
            }
        };
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(new KeyManager[]{identity.keyManager()}, new TrustManager[]{trust}, new SecureRandom());
        Socket raw = network.getSocketFactory().createSocket();
        SSLSocket socket = null;
        try {
            raw.connect(new InetSocketAddress(ip, port), 4000);
            raw.setTcpNoDelay(true);
            socket = (SSLSocket) ssl.getSocketFactory().createSocket(raw, ip, port, true);
            socket.setSoTimeout(10000);
            socket.startHandshake();
            return socket;
        } catch (Exception e) {
            try { if (socket != null) socket.close(); else raw.close(); } catch (IOException ignored) {}
            throw e;
        }
    }
}
