package io.github.remotewatch.googletv;

import android.net.Network;
import io.github.remotewatch.core.Diagnostics;
import io.github.remotewatch.core.AppShortcut;
import io.github.remotewatch.core.RemoteBackend;
import io.github.remotewatch.core.RemoteKey;
import io.github.remotewatch.firetv.DeviceStore;
import io.github.remotewatch.firetv.WifiSession;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLSocket;

/** A single authenticated remote session while this device is selected.
 * The reader handles server pings independently of user input. Closing the
 * selected remote / releasing Wi-Fi terminates the reader and its socket. */
public final class GoogleTvBackend implements RemoteBackend {
    private final WifiSession wifi;
    private final DeviceStore.Device device;
    private final Object lock = new Object();
    private Session session;
    private long generation;

    public GoogleTvBackend(WifiSession wifi, DeviceStore.Device device) {
        this.wifi = wifi; this.device = device;
    }
    @Override public String name() { return device.name(); }
    public static EnumSet<RemoteKey> basicKeys() {
        return EnumSet.of(RemoteKey.UP, RemoteKey.DOWN, RemoteKey.LEFT, RemoteKey.RIGHT,
                RemoteKey.OK, RemoteKey.BACK, RemoteKey.HOME, RemoteKey.MENU, RemoteKey.PLAY_PAUSE);
    }
    @Override public void ping() throws Exception { connected(); }
    @Override public Set<RemoteKey> capabilities() throws Exception {
        Session s = connected();
        EnumSet<RemoteKey> keys = basicKeys();
        if ((s.features & GoogleTvWire.VOLUME) != 0)
            keys.addAll(EnumSet.of(RemoteKey.VOLUME_UP, RemoteKey.VOLUME_DOWN, RemoteKey.MUTE));
        return keys;
    }
    @Override public void press(RemoteKey key) throws Exception {
        Session s = connected();
        if ((s.features & GoogleTvWire.VOLUME) == 0 &&
                (key == RemoteKey.VOLUME_UP || key == RemoteKey.VOLUME_DOWN || key == RemoteKey.MUTE))
            throw new IOException("TV does not advertise volume control.");
        // Never replay an input after an ambiguous write failure.
        try { s.send(GoogleTvWire.press(key)); }
        catch (IOException e) { s.close(); throw e; }
    }
    @Override public void launchApp(String target) throws Exception {
        if (!AppShortcut.validTarget(target, true)) throw new IOException("Invalid app ID or link.");
        Session s = connected();
        if ((s.features & GoogleTvWire.APP_LINK) == 0) throw new IOException("TV does not advertise app launch.");
        try { s.send(GoogleTvWire.launchApp(target)); }
        catch (IOException e) { s.close(); throw e; }
    }
    private Session connected() throws Exception {
        final long attempt;
        synchronized (lock) { attempt = generation; }
        Network network = wifi.acquire();
        Session previous;
        synchronized (lock) {
            if (generation != attempt) throw new IOException("Remote inactive; reopen and retry.");
            if (session != null && session.ready() && network.equals(session.network)) return session;
            previous = session;
            session = null;
        }
        if (previous != null) previous.close();
        long started = Diagnostics.now();
        GoogleTvIdentity identity = GoogleTvIdentity.load(device.id());
        SSLSocket socket = GoogleTvTls.connect(network, device.ip(), 6466, identity, device.fingerprint());
        Session created = new Session(network, socket);
        boolean accepted;
        synchronized (lock) {
            accepted = generation == attempt;
            if (accepted) session = created;
        }
        if (!accepted) {
            created.close();
            throw new IOException("Remote inactive; reopen and retry.");
        }
        try {
            socket.setSoTimeout(16000);
            Thread reader = new Thread(created::read, "GoogleTV-reader");
            reader.setDaemon(true);
            reader.start();
            if (!created.started.await(10, TimeUnit.SECONDS) || !created.ready())
                throw new IOException("Google TV did not start a remote session.");
            Diagnostics.event("GTV_REMOTE", "READY FEATURES=" + created.features, Diagnostics.now() - started);
            return created;
        } catch (Exception e) { created.close(); throw e; }
    }
    /** Invalidate immediately on any thread; TLS shutdown must never run on the UI. */
    public void close() {
        Session previous;
        synchronized (lock) {
            generation++;
            previous = session;
            session = null;
        }
        if (previous != null) previous.closeAsync();
    }
    private static final class Session {
        final Network network;
        final SSLSocket socket;
        final CountDownLatch started = new CountDownLatch(1);
        final SessionShutdown shutdown = new SessionShutdown(started, this::closeTransport);
        volatile boolean remoteStarted;
        volatile int features;
        final Object outputLock = new Object();
        Session(Network network, SSLSocket socket) { this.network = network; this.socket = socket; }
        boolean ready() { return !shutdown.isClosed() && remoteStarted && (features & GoogleTvWire.KEY) != 0; }
        void send(byte[] payload) throws IOException {
            synchronized (outputLock) {
                if (shutdown.isClosed()) throw new IOException("Google TV connection closed. Retry.");
                GoogleTvWire.sendFrame(socket.getOutputStream(), payload);
            }
        }
        void read() {
            try {
                while (!shutdown.isClosed()) {
                    List<GoogleTvWire.Field> f = GoogleTvWire.parse(GoogleTvWire.readFrame(socket.getInputStream()));
                    if (GoogleTvWire.field(f, 1) != null) {
                        features = (int) GoogleTvWire.number(GoogleTvWire.parse(GoogleTvWire.nested(f, 1)), 1)
                                & GoogleTvWire.FEATURES;
                        if ((features & GoogleTvWire.KEY) == 0) throw new IOException("TV does not support remote keys.");
                        send(GoogleTvWire.configure(features));
                    }
                    if (GoogleTvWire.field(f, 2) != null) send(GoogleTvWire.active(features));
                    if (GoogleTvWire.field(f, 8) != null) {
                        long id = GoogleTvWire.number(GoogleTvWire.parse(GoogleTvWire.nested(f, 8)), 1);
                        send(GoogleTvWire.pong(id));
                    }
                    if (GoogleTvWire.field(f, 40) != null) { remoteStarted = true; started.countDown(); }
                    if (GoogleTvWire.field(f, 3) != null) Diagnostics.event("GTV_REMOTE", "SERVER_ERROR", -1);
                }
            } catch (Exception error) {
                if (!shutdown.isClosed()) Diagnostics.event("GTV_REMOTE", error instanceof SocketTimeoutException
                        ? "IDLE_TIMEOUT" : "READ_" + error.getClass().getSimpleName(), -1);
            } finally { close(); }
        }
        void close() { shutdown.close(); }
        void closeAsync() { shutdown.closeAsync(); }
        private void closeTransport() {
            try { socket.close(); }
            catch (IOException | RuntimeException e) {
                Diagnostics.event("GTV_CLOSE", e.getClass().getSimpleName(), -1);
            }
        }
    }
}
