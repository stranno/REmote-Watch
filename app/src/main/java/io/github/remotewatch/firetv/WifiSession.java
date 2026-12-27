package io.github.remotewatch.firetv;

import android.content.Context;
import io.github.remotewatch.core.Diagnostics;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.SystemClock;
import java.io.IOException;

/**
 * An explicitly requested Wi-Fi lease scoped to the foreground remote.
 *
 * Wear OS can switch its Wi-Fi radio off while tunnelling internet traffic
 * through a Bluetooth-connected phone. Enumerating existing networks alone
 * cannot acquire the watch's own LAN connection.
 *
 * All HTTP and TCP calls use the returned Network; never bind the process or
 * fall back to the phone, cellular or VPN. Waiting is on the app worker.
 */
public final class WifiSession {
    private static final long WAIT_MS = 20_000L;
    private final ConnectivityManager manager;
    private final Object lock = new Object();
    private boolean foreground;
    private ConnectivityManager.NetworkCallback request;
    private Network network;
    private boolean unavailable;
    private long startedAt;
    private long lastAcquisitionMs = -1;

    public WifiSession(Context context) {
        manager = context.getApplicationContext().getSystemService(ConnectivityManager.class);
    }

    /** Called by Activity.onStart. Does not power up Wi-Fi by itself. */
    public void start() {
        synchronized (lock) { foreground = true; }
    }

    /** Called by Activity.onStop. Cancels any pending request and wakes waiters. */
    public void stop() {
        release(false);
    }

    /** Let Wear OS power down the radio after foreground inactivity. */
    public void releaseIdle() {
        release(true);
    }

    private void release(boolean keepForeground) {
        ConnectivityManager.NetworkCallback old;
        synchronized (lock) {
            if (!keepForeground) foreground = false;
            old = request;
            request = null;
            network = null;
            unavailable = false;
            lock.notifyAll();
        }
        unregister(old);
        if (old != null) Diagnostics.event("WIFI", keepForeground ? "IDLE_RELEASE" : "STOP", -1);
    }

    private void unregister(ConnectivityManager.NetworkCallback old) {
        if (old == null) return;
        try {
            manager.unregisterNetworkCallback(old);
        } catch (IllegalArgumentException alreadyReleased) {
            // Android can already have released a request that timed out.
        }
    }

    public boolean hasLease() {
        synchronized (lock) { return request != null; }
    }

    public long lastAcquisitionMs() {
        synchronized (lock) { return lastAcquisitionMs; }
    }

    private void beginLocked() throws IOException {
        if (manager == null) throw new IOException("Network service unavailable.");
        startedAt = SystemClock.elapsedRealtime();
        Diagnostics.event("WIFI", "REQUEST", -1);
        lastAcquisitionMs = -1;
        unavailable = false;
        ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network available) {
                synchronized (lock) {
                    if (request != this || !foreground) return;
                    network = available;
                    unavailable = false;
                    lastAcquisitionMs = SystemClock.elapsedRealtime() - startedAt;
                    Diagnostics.event("WIFI", "AVAILABLE", lastAcquisitionMs);
                    lock.notifyAll();
                }
            }

            @Override public void onLost(Network lost) {
                synchronized (lock) {
                    if (request != this || !lost.equals(network)) return;
                    network = null;
                    Diagnostics.event("WIFI", "LOST", -1);
                    startedAt = SystemClock.elapsedRealtime();
                    lastAcquisitionMs = -1;
                    lock.notifyAll();
                }
            }

            @Override public void onUnavailable() {
                synchronized (lock) {
                    if (request != this) return;
                    Diagnostics.event("WIFI", "UNAVAILABLE", SystemClock.elapsedRealtime() - startedAt);
                    unavailable = true;
                    network = null;
                    lock.notifyAll();
                }
            }
        };
        request = callback;
        // Don't require VALIDATED/internet reachability: the TV is a local host.
        NetworkRequest wifiOnly = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build();
        try {
            manager.requestNetwork(wifiOnly, callback, (int) WAIT_MS);
        } catch (RuntimeException error) {
            request = null;
            network = null;
            throw new IOException("Could not request watch Wi-Fi. Check Wi-Fi settings.", error);
        }
    }

    /**
     * Debug-only foreground lease, requested asynchronously. Never waits for Wi-Fi
     * on the UI thread, never binds process-wide traffic, and never polls.
     */
    public void requestDebugLease() throws IOException {
        ConnectivityManager.NetworkCallback old = null;
        try {
            synchronized (lock) {
                if (!foreground) throw new IOException("Remote inactive; reopen it and retry.");
                if (request != null && unavailable) {
                    old = request;
                    request = null;
                    network = null;
                    unavailable = false;
                    lock.notifyAll();
                }
                if (request == null) {
                    beginLocked();
                    Diagnostics.event("WIFI_DEBUG", "REQUESTED", -1);
                } else Diagnostics.event("WIFI_DEBUG", network != null ? "ALREADY_AVAILABLE" : "ALREADY_PENDING", -1);
            }
        } finally {
            unregister(old);
        }
    }

    /** Local state only; no network addresses or polling. */
    public String debugState() {
        synchronized (lock) {
            if (!foreground) return "inactive";
            if (network != null) return "available";
            if (unavailable) return "unavailable";
            return request == null ? "released" : "pending";
        }
    }

    /**
     * Return a directly routed Wi-Fi Network, waiting for acquisition if needed.
     * Each wait is bounded, including after a lost connection. No polling.
     */
    public Network acquire() throws IOException {
        ConnectivityManager.NetworkCallback old = null;
        synchronized (lock) {
            if (!foreground) throw new IOException("Remote inactive; reopen it and retry.");
            if (request == null) beginLocked();
            ConnectivityManager.NetworkCallback expected = request;
            long deadline = SystemClock.elapsedRealtime() + WAIT_MS;
            while (foreground && request == expected && network == null && !unavailable) {
                long remaining = deadline - SystemClock.elapsedRealtime();
                if (remaining <= 0) break;
                try {
                    lock.wait(remaining);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Wi-Fi request interrupted.", error);
                }
            }
            if (!foreground || request != expected)
                throw new IOException("Remote inactive; reopen it and retry.");
            if (network != null) return network;
            old = request;
            request = null;
            network = null;
            unavailable = false;
            lock.notifyAll();
        }
        unregister(old);
        throw new IOException("No watch Wi-Fi after 20 s. Check saved Wi-Fi and retry.");
    }
}
