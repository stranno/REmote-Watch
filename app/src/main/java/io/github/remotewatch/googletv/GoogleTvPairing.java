package io.github.remotewatch.googletv;

import io.github.remotewatch.core.Diagnostics;
import io.github.remotewatch.firetv.DeviceStore;
import io.github.remotewatch.firetv.WifiSession;
import java.io.IOException;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.UUID;
import javax.net.ssl.SSLSocket;

/** One interactive pairing exchange; no code or secret is logged. */
public final class GoogleTvPairing implements AutoCloseable {
    private final String id, ip, name;
    private final GoogleTvIdentity identity;
    private final SSLSocket socket;
    private final X509Certificate server;
    private boolean retained;
    private GoogleTvPairing(String id, String ip, String name, GoogleTvIdentity identity,
                            SSLSocket socket, X509Certificate server) {
        this.id = id; this.ip = ip; this.name = name;
        this.identity = identity; this.socket = socket; this.server = server;
    }
    public static GoogleTvPairing begin(WifiSession wifi, String ip, String name) throws Exception {
        String id = UUID.randomUUID().toString();
        SSLSocket socket = null;
        try {
            GoogleTvIdentity identity = GoogleTvIdentity.create(id);
            socket = GoogleTvTls.connect(wifi.acquire(), ip, 6467, identity, null);
            X509Certificate cert = (X509Certificate) socket.getSession().getPeerCertificates()[0];
            exchange(socket, GoogleTvWire.pairRequest(), 11);
            exchange(socket, GoogleTvWire.pairOptions(), 20);
            exchange(socket, GoogleTvWire.pairConfiguration(), 31);
            Diagnostics.event("GTV_PAIR", "CODE_REQUESTED", -1);
            return new GoogleTvPairing(id, ip, name, identity, socket, cert);
        } catch (Exception e) {
            if (socket != null) try { socket.close(); } catch (IOException ignored) {}
            GoogleTvIdentity.delete(id);
            throw e;
        }
    }
    private static void exchange(SSLSocket socket, byte[] command, int expected) throws Exception {
        GoogleTvWire.sendFrame(socket.getOutputStream(), command);
        GoogleTvWire.expectPair(GoogleTvWire.readFrame(socket.getInputStream()), expected);
    }
    public DeviceStore.Device finish(String code) throws Exception {
        byte[] secret = GoogleTvWire.pairingSecret((RSAPublicKey) identity.certificate.getPublicKey(),
                (RSAPublicKey) server.getPublicKey(), code);
        exchange(socket, GoogleTvWire.pairSecret(secret), 41);
        Diagnostics.event("GTV_PAIR", "ACCEPTED", -1);
        return new DeviceStore.Device(id, DeviceStore.Kind.GOOGLE_TV, name, ip,
                GoogleTvTls.fingerprint(server), "");
    }
    /** Called only after the new encrypted record is committed. */
    public void retain() { retained = true; }
    @Override public void close() {
        try { socket.close(); } catch (IOException ignored) {}
        if (!retained) GoogleTvIdentity.delete(id);
    }
}
