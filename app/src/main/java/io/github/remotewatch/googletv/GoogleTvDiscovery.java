package io.github.remotewatch.googletv;

import android.content.Context;
import android.net.Network;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import io.github.remotewatch.core.Diagnostics;
import io.github.remotewatch.core.Protocol;
import io.github.remotewatch.firetv.DeviceStore;
import io.github.remotewatch.firetv.WifiSession;
import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Bounded, user-initiated service discovery, bound to the watch Wi-Fi. */
public final class GoogleTvDiscovery {
    private static final String TYPE = "_androidtvremote2._tcp.";
    public record Candidate(String ip, String name) {
        public String label() { return name + "\n" + ip; }
    }
    private GoogleTvDiscovery() {}
    @SuppressWarnings("deprecation")
    public static List<Candidate> scan(Context context, WifiSession wifi) throws Exception {
        if (Build.VERSION.SDK_INT < 33)
            throw new IOException("Automatic Google TV discovery needs Android 13+. Use manual IP.");
        NsdManager nsd = context.getSystemService(NsdManager.class);
        if (nsd == null) throw new IOException("Discovery unavailable. Use manual IP.");
        Network network = wifi.acquire();
        Map<String, NsdServiceInfo> found = new LinkedHashMap<>();
        CountDownLatch ended = new CountDownLatch(1);
        AtomicReference<Integer> error = new AtomicReference<>();
        NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String type) {}
            @Override public void onServiceFound(NsdServiceInfo info) {
                synchronized (found) { if (found.size() < 12) found.put(info.getServiceName(), info); }
            }
            @Override public void onServiceLost(NsdServiceInfo info) {
                synchronized (found) { found.remove(info.getServiceName()); }
            }
            @Override public void onDiscoveryStopped(String type) { ended.countDown(); }
            @Override public void onStartDiscoveryFailed(String type, int code) { error.set(code); ended.countDown(); }
            @Override public void onStopDiscoveryFailed(String type, int code) { ended.countDown(); }
        };
        long start = Diagnostics.now();
        nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, network, context.getMainExecutor(), listener);
        try { ended.await(3500, TimeUnit.MILLISECONDS); }
        finally {
            try { nsd.stopServiceDiscovery(listener); } catch (RuntimeException ignored) {}
        }
        if (error.get() != null) throw new IOException("Google TV discovery failed. Try manual IP.");
        List<NsdServiceInfo> services;
        synchronized (found) { services = new ArrayList<>(found.values()); }
        Map<String, Candidate> result = new LinkedHashMap<>();
        long until = Diagnostics.now() + 5500;
        for (NsdServiceInfo info : services) {
            long remaining = until - Diagnostics.now();
            if (remaining <= 0) break;
            AtomicReference<NsdServiceInfo> resolved = new AtomicReference<>();
            CountDownLatch done = new CountDownLatch(1);
            NsdManager.ResolveListener listenerForService = new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo s, int code) { done.countDown(); }
                @Override public void onServiceResolved(NsdServiceInfo s) { resolved.set(s); done.countDown(); }
            };
            nsd.resolveService(info, context.getMainExecutor(), listenerForService);
            try {
                if (!done.await(Math.min(1800, remaining), TimeUnit.MILLISECONDS)) {
                    // Android 13 has no platform cancellation API. Avoid overlapping resolves there.
                    if (Build.VERSION.SDK_INT < 34) break;
                    continue;
                }
            } finally {
                if (Build.VERSION.SDK_INT >= 34 && done.getCount() != 0) {
                    try { nsd.stopServiceResolution(listenerForService); }
                    catch (IllegalArgumentException alreadyFinished) { /* raced a callback */ }
                }
            }
            NsdServiceInfo s = resolved.get();
            if (s == null || s.getPort() != 6466) continue;
            List<InetAddress> addresses = new ArrayList<>();
            if (Build.VERSION.SDK_INT >= 34) addresses.addAll(s.getHostAddresses());
            else if (s.getHost() != null) addresses.add(s.getHost());
            for (InetAddress address : addresses) {
                String ip = address.getHostAddress();
                if (Protocol.privateIpv4(ip)) {
                    result.putIfAbsent(ip, new Candidate(ip, DeviceStore.cleanName(s.getServiceName(), DeviceStore.Kind.GOOGLE_TV)));
                    break;
                }
            }
        }
        Diagnostics.event("GTV_DISCOVERY", "RESULTS=" + result.size(), Diagnostics.now() - start);
        return new ArrayList<>(result.values());
    }
}
