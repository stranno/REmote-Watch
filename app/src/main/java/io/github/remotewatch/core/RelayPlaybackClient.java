package io.github.remotewatch.core;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Network;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import io.github.remotewatch.firetv.WifiSession;
import relay.remote.PlaybackWire;
import relay.remote.TrackWire;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** Dedicated Relay identity and encrypted per-TV credential; never reuses Fire/Google pairing secrets. */
public final class RelayPlaybackClient {
    private static final String ALIAS = "remote_watch_relay_playback_v1";
    private final SharedPreferences prefs;
    private final WifiSession wifi;

    public RelayPlaybackClient(Context context, WifiSession wifi) {
        prefs = context.getSharedPreferences("relay_playback", Context.MODE_PRIVATE);
        this.wifi = wifi;
    }

    public boolean paired(String id) { return prefs.contains(id); }
    public static final class TooManyTracks extends IOException {}

    public TrackWire.Page tracks(String id, String ip, String session, TrackWire.Kind kind,
                                 CommandGuard guard) throws Exception {
        String[] auth = load(id);
        String revision = "-";
        int total = -1;
        java.util.List<TrackWire.Row> rows = new java.util.ArrayList<>();
        do {
            int offset = rows.size();
            String query = TrackWire.request(auth[1], session, kind, revision, offset, false);
            String reply = exchange(ip, auth[0], query, guard);
            if (PlaybackWire.error("LIMIT").equals(reply)) throw new TooManyTracks();
            TrackWire.Page page = TrackWire.parse(reply,
                    session, kind, revision, offset);
            if (total >= 0 && total != page.total()) throw new TrackWire.Stale();
            total = page.total();
            revision = page.revision();
            rows.addAll(page.rows());
        } while (rows.size() < total);
        return new TrackWire.Page(revision, total, rows);
    }

    public PlaybackWire.Snapshot selectTrack(String id, String ip, String session, TrackWire.Kind kind,
                                             String revision, int index, CommandGuard guard) throws Exception {
        String[] auth = load(id);
        String query = TrackWire.request(auth[1], session, kind, revision, index, true);
        String reply = exchange(ip, auth[0], query, guard);
        TrackWire.checkError(PlaybackWire.fields(reply));
        PlaybackWire.Snapshot result = PlaybackWire.snapshot(reply);
        if (!result.session.equals(session)) throw new TrackWire.Stale();
        return result;
    }

    public void forget(String id) { prefs.edit().remove(id).apply(); }

    /** Records use the device ID as authenticated data. Re-encrypt on ID change. */
    public void transfer(String previous, String next) throws Exception {
        if (!paired(previous) || previous.equals(next)) return;
        String[] credentials = load(previous);
        save(next, credentials[0], credentials[1]);
    }

    private static synchronized SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore"); store.load(null);
        if (!store.containsAlias(ALIAS)) {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build());
            return generator.generateKey();
        }
        return (SecretKey) store.getKey(ALIAS, null);
    }

    private void save(String id, String fingerprint, String token) throws Exception {
        if (!PlaybackWire.isToken(fingerprint) || !PlaybackWire.isToken(token)) throw new IOException("Invalid pairing");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        cipher.updateAAD(id.getBytes(StandardCharsets.US_ASCII));
        byte[] iv = cipher.getIV();
        byte[] encrypted = cipher.doFinal((fingerprint + " " + token).getBytes(StandardCharsets.US_ASCII));
        byte[] record = new byte[iv.length + encrypted.length];
        System.arraycopy(iv, 0, record, 0, iv.length);
        System.arraycopy(encrypted, 0, record, iv.length, encrypted.length);
        if (iv.length != 12 || !prefs.edit().putString(id, Base64.encodeToString(record, Base64.NO_WRAP)).commit())
            throw new IOException("Could not save Relay pairing");
    }

    private String[] load(String id) throws Exception {
        String encoded = prefs.getString(id, null);
        if (encoded == null || encoded.length() > 512) throw new IOException("Pair Relay first");
        byte[] record = Base64.decode(encoded, Base64.NO_WRAP);
        if (record.length < 28) throw new IOException("Invalid Relay pairing");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Arrays.copyOf(record, 12)));
        cipher.updateAAD(id.getBytes(StandardCharsets.US_ASCII));
        String[] result = new String(cipher.doFinal(record, 12, record.length - 12),
                StandardCharsets.US_ASCII).split(" ", -1);
        if (result.length != 2 || !PlaybackWire.isToken(result[0]) || !PlaybackWire.isToken(result[1]))
            throw new IOException("Invalid Relay pairing");
        return result;
    }

    /** Unpinned TLS used only to display a public fingerprint. No request or credentials are sent. */
    public String inspect(String ip) throws Exception {
        try (SSLSocket socket = connect(ip, null)) {
            return PlaybackWire.fingerprint((X509Certificate)socket.getSession().getPeerCertificates()[0]);
        }
    }

    /** The caller must visually compare the fingerprint before submitting the PIN. */
    public void pair(String id, String ip, String fingerprint, String pin) throws Exception {
        if (!PlaybackWire.isToken(fingerprint) || !PlaybackWire.isPin(pin)) throw new IOException("Invalid pair information");
        String response = exchange(ip, fingerprint, PlaybackWire.pair(pin), CommandGuard.UNRESTRICTED);
        String[] f = PlaybackWire.fields(response);
        if (f.length == 3 && "ERR".equals(f[1])) throw new IOException("Relay: " + PlaybackWire.safeError(f[2]));
        if (f.length != 3 || !"TOKEN".equals(f[1]) || !PlaybackWire.isToken(f[2]))
            throw new IOException("Invalid pair response");
        save(id, fingerprint, f[2]);
    }

    public PlaybackWire.Snapshot request(String id, String ip, String verb, String session, long chapter,
                                         CommandGuard guard) throws Exception {
        String[] credential = load(id);
        String response = exchange(ip, credential[0], PlaybackWire.command(verb, credential[1], session, chapter), guard);
        return PlaybackWire.snapshot(response);
    }

    private String exchange(String ip, String pin, String request, CommandGuard guard) throws Exception {
        guard.check();
        try (SSLSocket socket = connect(ip, pin)) {
            guard.check();
            PlaybackWire.write(socket.getOutputStream(), request);
            return PlaybackWire.read(socket.getInputStream());
        }
    }

    private SSLSocket connect(String ip, String pin) throws Exception {
        if (!Protocol.privateIpv4(ip)) throw new IOException("Private IPv4 required");
        Network network = wifi.acquire();
        SSLContext ssl = SSLContext.getInstance("TLS");
        X509TrustManager trust = new X509TrustManager() {
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            @Override public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
                throw new CertificateException("Client trust unavailable");
            }
            @Override public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
                try {
                    if (chain == null || chain.length == 0) throw new CertificateException("Missing Relay identity");
                    String seen = PlaybackWire.fingerprint(chain[0]);
                    if (pin != null && !PlaybackWire.equalSecret(pin, seen)) throw new CertificateException("Relay identity changed");
                } catch (CertificateException error) { throw error; }
                catch (Exception error) { throw new CertificateException(error); }
            }
        };
        ssl.init(new javax.net.ssl.KeyManager[0], new TrustManager[]{trust}, null);
        Socket raw = network.getSocketFactory().createSocket();
        SSLSocket socket = null;
        try {
            raw.connect(new InetSocketAddress(ip, PlaybackWire.PORT), 2200);
            raw.setTcpNoDelay(true);
            socket = (SSLSocket)ssl.getSocketFactory().createSocket(raw, ip, PlaybackWire.PORT, true);
            socket.setEnabledProtocols(Arrays.stream(socket.getSupportedProtocols())
                    .filter(p -> p.equals("TLSv1.2") || p.equals("TLSv1.3")).toArray(String[]::new));
            socket.setSoTimeout(3500);
            socket.startHandshake();
            return socket;
        } catch (Exception error) {
            try { if (socket != null) socket.close(); else raw.close(); } catch (IOException ignored) {}
            throw error;
        }
    }
}
