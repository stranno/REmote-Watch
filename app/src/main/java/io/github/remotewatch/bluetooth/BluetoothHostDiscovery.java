package io.github.remotewatch.bluetooth;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import io.github.remotewatch.core.Diagnostics;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** One user-initiated Classic discovery session. All methods/callbacks run on the UI thread. */
public final class BluetoothHostDiscovery {
    private static final long TIMEOUT_MS = 20_000L;
    private static final int MAX_HOSTS = 32;
    private final Context context;
    private final BluetoothAdapter adapter;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final LinkedHashMap<String, Host> found = new LinkedHashMap<>();
    private boolean listening, scanning;
    private long started;
    private Consumer<List<Host>> completion;
    private final Runnable timeout = () -> finish(true, "TIMEOUT");

    public BluetoothHostDiscovery(Context source) {
        context = source.getApplicationContext();
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        adapter = manager == null ? null : manager.getAdapter();
    }

    public static final class Host {
        public final BluetoothDevice device;
        public final String name, address;
        public final boolean bonded;
        public final int deviceClass;
        private Host(BluetoothDevice device, String name, String address, boolean bonded, int deviceClass) {
            this.device = device; this.name = name; this.address = address;
            this.bonded = bonded; this.deviceClass = deviceClass;
        }
        private boolean likelyTv() {
            String lower = name.toLowerCase(Locale.ROOT);
            return lower.contains("fire tv") || lower.contains("firetv") || lower.contains("amazon")
                    || lower.contains("android tv") || lower.contains("google tv");
        }
        public String label() {
            return name + " · " + (bonded ? "paired" : "new") + "\n" + address
                    + (deviceClass < 0 ? "" : " · Class 0x" + Integer.toHexString(deviceClass));
        }
    }

    @SuppressWarnings("deprecation")
    static BluetoothDevice deviceFrom(Intent intent) {
        if (Build.VERSION.SDK_INT >= 33)
            return intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
        return (BluetoothDevice) intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
    }

    @SuppressWarnings("deprecation")
    private static BluetoothClass classFrom(Intent intent) {
        if (Build.VERSION.SDK_INT >= 33)
            return intent.getParcelableExtra(BluetoothDevice.EXTRA_CLASS, BluetoothClass.class);
        return (BluetoothClass) intent.getParcelableExtra(BluetoothDevice.EXTRA_CLASS);
    }

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context ctx, Intent intent) {
            if (!scanning) return;
            String action = intent.getAction();
            if (BluetoothDevice.ACTION_FOUND.equals(action)) {
                try { record(intent); }
                catch (RuntimeException error) { Diagnostics.event("HID_SCAN", "RESULT_UNAVAILABLE", -1); }
            } else if (BluetoothAdapter.ACTION_DISCOVERY_STARTED.equals(action)) {
                Diagnostics.event("HID_SCAN", "STARTED", -1);
            } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(action)) {
                try {
                    // Ignore a stale finish broadcast from an earlier inquiry.
                    if (adapter != null && !adapter.isDiscovering()) finish(false, "FINISHED");
                } catch (RuntimeException error) {
                    finish(true, "STATE_UNAVAILABLE");
                }
            }
        }
    };

    private void record(Intent intent) {
        BluetoothDevice device = deviceFrom(intent);
        if (device == null || device.getType() == BluetoothDevice.DEVICE_TYPE_LE) return;
        String address = device.getAddress();
        if (!BluetoothAdapter.checkBluetoothAddress(address)) return;
        Host previous = found.get(address);
        if (previous == null && found.size() >= MAX_HOSTS) return;
        String name = intent.getStringExtra(BluetoothDevice.EXTRA_NAME);
        if (name == null || name.trim().isEmpty()) name = device.getName();
        if (name == null || name.trim().isEmpty()) name = previous == null ? "Unknown device" : previous.name;
        name = name.replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").trim();
        if (name.isEmpty()) name = "Unknown device";
        if (name.length() > 60) name = name.substring(0, 60);
        BluetoothClass clazz = classFrom(intent);
        if (clazz == null) clazz = device.getBluetoothClass();
        int deviceClass = clazz == null ? -1 : clazz.getDeviceClass();
        boolean bonded = device.getBondState() == BluetoothDevice.BOND_BONDED;
        found.put(address, new Host(device, name, address, bonded, deviceClass));
        if (previous == null)
            Diagnostics.event("HID_SCAN_RESULT", "CLASS=" + deviceClass + " BONDED=" + bonded, -1);
    }

    public void start(Consumer<List<Host>> onComplete) throws IOException {
        if (adapter == null || !adapter.isEnabled()) throw new IOException("Enable Bluetooth first.");
        if (scanning || adapter.isDiscovering()) throw new IOException("Bluetooth scan already running. Retry shortly.");
        completion = onComplete;
        found.clear();
        started = Diagnostics.now();
        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_FOUND);
        filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED);
        filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        try {
            // Bluetooth broadcasts may come from the privileged Bluetooth process.
            if (Build.VERSION.SDK_INT >= 33)
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            else context.registerReceiver(receiver, filter);
            listening = true;
            scanning = true;
            Diagnostics.event("HID_SCAN", "REQUEST", -1);
            if (!adapter.startDiscovery()) {
                // We never acquired a scan to cancel.
                scanning = false;
                Diagnostics.event("HID_SCAN", "REJECTED", -1);
                throw new IOException("Bluetooth scan rejected. Check permissions and retry.");
            }
            handler.postDelayed(timeout, TIMEOUT_MS);
        } catch (RuntimeException error) {
            Diagnostics.failure("HID_SCAN", error, started);
            cancel();
            throw new IOException("Bluetooth discovery unavailable. Check permissions.", error);
        } catch (IOException error) {
            cancel();
            throw error;
        }
    }

    private void clean(boolean cancelScan) {
        boolean ownedScan = scanning;
        scanning = false;
        completion = null;
        handler.removeCallbacks(timeout);
        if (listening) {
            try { context.unregisterReceiver(receiver); } catch (RuntimeException ignored) {}
            listening = false;
        }
        if (ownedScan && cancelScan && adapter != null) {
            try { adapter.cancelDiscovery(); }
            catch (RuntimeException error) { Diagnostics.event("HID_SCAN", "CANCEL_ERROR", -1); }
        }
    }

    private void finish(boolean cancelScan, String reason) {
        if (!scanning) return;
        Consumer<List<Host>> done = completion;
        List<Host> result = new ArrayList<>(found.values());
        result.sort(Comparator.comparing((Host h) -> !h.likelyTv())
                .thenComparing(h -> h.name.toLowerCase(Locale.ROOT)));
        Diagnostics.event("HID_SCAN", reason + " COUNT=" + result.size(), Diagnostics.now() - started);
        clean(cancelScan);
        found.clear();
        if (done != null) done.accept(result);
    }

    /** Abandon results and cancel our inquiry on Activity stop or backend switch. */
    public void cancel() {
        if (scanning) Diagnostics.event("HID_SCAN", "CANCELLED", Diagnostics.now() - started);
        clean(true);
        found.clear();
    }
}
