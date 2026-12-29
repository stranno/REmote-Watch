package io.github.remotewatch.googletv;

import android.net.Network;
import io.github.remotewatch.core.Diagnostics;
import io.github.remotewatch.core.AppShortcut;
import io.github.remotewatch.core.RemoteBackend;
import io.github.remotewatch.core.RemoteKey;
import io.github.remotewatch.core.CommandGuard;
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
    @Override public void press(RemoteKey key, CommandGuard guard) throws Exception {
        guard.check();
        Session s = connected();
        if ((s.features & GoogleTvWire.VOLUME) == 0 &&
                (key == RemoteKey.VOLUME_UP || key == RemoteKey.VOLUME_DOWN || key == RemoteKey.MUTE))
            throw new IOException("TV does not advertise volume control.");
        // Never replay an input after an ambiguous write failure.
        try { s.send(GoogleTvWire.press(key), guard); }
        catch (IOException e) { s.close(); throw e; }
    }
    @Override public void launchApp(String target, CommandGuard guard) throws Exception {
        guard.check();
        if (!AppShortcut.validTarget(target, true)) throw new IOException("Invalid app ID or link.");
        Session s = connected();
        if ((s.features & GoogleTvWire.APP_LINK) == 0) throw new IOException("TV does not advertise app launch.");
        LaunchObservation observation = new LaunchObservation();
        s.launchObservation = observation;
        long start = Diagnostics.now();
        try {
            Diagnostics.event("GTV_APP", AppShortcut.packageId(target) ? "PLAY_HTTPS" : "DEEP_LINK", -1);
            try { s.send(GoogleTvWire.launchApp(target), guard); }
            catch (IOException e) { s.close(); throw e; }
            // There is no positive app-open acknowledgement in Remote v2.
            // A short bounded observation catches explicit remote errors without retrying.
            if (observation.rejected.await(650, TimeUnit.MILLISECONDS)) {
                Diagnostics.event("GTV_APP", "REJECTED_" + observation.code, Diagnostics.now() - start);
                throw new IOException("TV rejected app link (code " + observation.code + ").");
            }
            Diagnostics.event("GTV_APP", "SENT_NO_ACK", Diagnostics.now() - start);
        } finally {
            s.launchObservation = null;
        }
    }

    private static final class LaunchObservation {
        final CountDownLatch rejected = new CountDownLatch(1);
        volatile long code;
        void reject(long code) {
            this.code = code;
            rejected.countDown();
        }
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
            if (!created.started.await(10, TimeUnit.SECONDS))
                throw new SocketTimeoutException("Remote startup timeout");
            if (!created.ready()) {
                if (created.failure instanceof javax.net.ssl.SSLProtocolException)
                    throw new StartupTlsFailure(created.failure);
                throw new IOException("Google TV session closed.", created.failure);
            }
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
    /** The watch cannot infer revocation from a TLS alert alone. */
    public static final class StartupTlsFailure extends IOException {
        StartupTlsFailure(Throwable cause) { super("Google TV TLS session closed.", cause); }
    }

    private static final class Session {
        volatile Exception failure;
        final Network network;
        final SSLSocket socket;
        final CountDownLatch started = new CountDownLatch(1);
        final SessionShutdown shutdown = new SessionShutdown(started, this::closeTransport);
        volatile boolean remoteStarted;
        volatile int features;
        volatile LaunchObservation launchObservation;
        final Object outputLock = new Object();
        Session(Network network, SSLSocket socket) { this.network = network; this.socket = socket; }
        boolean ready() { return !shutdown.isClosed() && remoteStarted && (features & GoogleTvWire.KEY) != 0; }
        void send(byte[] payload) throws IOException {
            send(payload, CommandGuard.UNRESTRICTED);
        }
        void send(byte[] payload, CommandGuard guard) throws IOException {
            synchronized (outputLock) {
                guard.check();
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
                    if (GoogleTvWire.field(f, 3) != null) {
                        List<GoogleTvWire.Field> error = GoogleTvWire.parse(GoogleTvWire.nested(f, 3));
                        long code = GoogleTvWire.number(error, 1);
                        Diagnostics.event("GTV_REMOTE", "SERVER_ERROR_" + code, -1);
                        LaunchObservation pending = launchObservation;
                        // A single worker owns app/key commands. Match the offending message when supplied.
                        GoogleTvWire.Field offending = GoogleTvWire.field(error, 2);
                        if (pending != null && (offending == null || (offending.bytes != null
                                && GoogleTvWire.field(GoogleTvWire.parse(offending.bytes), 90) != null))) {
                            pending.reject(code);
                        }
                    }
                }
            } catch (Exception error) {
                failure = error;
                if (!shutdown.isClosed() && !remoteStarted)
                    Diagnostics.event("GTV_START", StartupAlert.classify(error), -1);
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
