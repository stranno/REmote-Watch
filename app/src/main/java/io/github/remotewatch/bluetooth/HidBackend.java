package io.github.remotewatch.bluetooth;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHidDevice;
import android.bluetooth.BluetoothHidDeviceAppSdpSettings;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import io.github.remotewatch.core.Diagnostics;
import io.github.remotewatch.core.HidReports;
import io.github.remotewatch.core.RemoteBackend;
import io.github.remotewatch.core.RemoteKey;
import java.io.IOException;
import java.util.EnumSet;
import java.util.Set;
import java.util.function.Consumer;

/** Foreground-only Classic Bluetooth HID peripheral. Host support is device-dependent. */
public final class HidBackend implements RemoteBackend {
    private final Context context;
    private final BluetoothAdapter adapter;
    private final Consumer<String> status;
    private BluetoothHidDevice profile;
    private BluetoothDevice host;
    private BluetoothDevice pendingBond;
    private boolean closed, foreground, requesting, registering, registered;
    private long registerStart;
    private boolean reportMode = true;
    private boolean receiverRegistered, retryAfterResume;

    public HidBackend(Context context, Consumer<String> status) {
        this.context = context.getApplicationContext();
        BluetoothManager manager = this.context.getSystemService(BluetoothManager.class);
        adapter = manager == null ? null : manager.getAdapter();
        this.status = status;
    }
    private void update(String message, String event) {
        Diagnostics.event("HID", event, -1);
        status.accept(message);
    }
    private static String bondState(int state) {
        return switch (state) {
            case BluetoothDevice.BOND_NONE -> "NONE";
            case BluetoothDevice.BOND_BONDING -> "BONDING";
            case BluetoothDevice.BOND_BONDED -> "BONDED";
            default -> "UNKNOWN";
        };
    }

    private static String scanMode(int mode) {
        return switch (mode) {
            case BluetoothAdapter.SCAN_MODE_NONE -> "NONE";
            case BluetoothAdapter.SCAN_MODE_CONNECTABLE -> "CONNECTABLE";
            case BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE -> "DISCOVERABLE";
            default -> "UNKNOWN";
        };
    }

    private final BroadcastReceiver observer = new BroadcastReceiver() {
        @Override public void onReceive(Context ctx, Intent intent) {
            // Diagnostics only: no automatic pairing, connecting or trust from broadcasts.
            String action = intent.getAction();
            if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(action)) {
                int previous = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, -1);
                Diagnostics.event("HID_BOND", bondState(previous)
                        + "->" + bondState(intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1)), -1);
                synchronized (HidBackend.this) {
                    if (closed || pendingBond == null) return;
                    try {
                        BluetoothDevice changed = BluetoothHostDiscovery.deviceFrom(intent);
                        if (!pendingBond.equals(changed)) return;
                        // Verify the actual state of the explicitly selected host.
                        // A broadcast never automatically starts a connection.
                        int state = pendingBond.getBondState();
                        if (state == BluetoothDevice.BOND_BONDED) {
                            pendingBond = null;
                            update("Paired · Connect paired host", "PAIR_BONDED");
                        } else if (state == BluetoothDevice.BOND_NONE && previous == BluetoothDevice.BOND_BONDING) {
                            pendingBond = null;
                            update("Pairing failed or cancelled", "PAIR_FAILED");
                        } else if (state == BluetoothDevice.BOND_BONDING) {
                            update("Confirm pairing on devices", "PAIR_BONDING");
                        }
                    } catch (RuntimeException error) {
                        Diagnostics.event("HID_PAIR", "STATE_UNAVAILABLE", -1);
                    }
                }
            } else if (BluetoothAdapter.ACTION_SCAN_MODE_CHANGED.equals(action)) {
                Diagnostics.event("HID_VISIBILITY", scanMode(intent.getIntExtra(BluetoothAdapter.EXTRA_SCAN_MODE, -1)), -1);
            }
        }
    };

    private void observe() {
        if (receiverRegistered) return;
        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        filter.addAction(BluetoothAdapter.ACTION_SCAN_MODE_CHANGED);
        try {
            // Bluetooth broadcasts may originate from the privileged Bluetooth process.
            if (Build.VERSION.SDK_INT >= 33)
                context.registerReceiver(observer, filter, Context.RECEIVER_EXPORTED);
            else context.registerReceiver(observer, filter);
            receiverRegistered = true;
        } catch (RuntimeException error) {
            Diagnostics.event("HID_OBSERVER", "UNAVAILABLE", -1);
        }
    }

    private String visibility() {
        try {
            if (adapter == null) return "NO_ADAPTER";
            return scanMode(adapter.getScanMode());
        } catch (SecurityException denied) {
            return "PERMISSION_DENIED";
        } catch (RuntimeException error) {
            return "UNAVAILABLE";
        }
    }

    /** Query current profile state on demand, in case a connection callback was missed. */
    public synchronized String checkState() {
        int paired = -1;
        int connected = -1;
        String visible = visibility();
        try { if (adapter != null) paired = adapter.getBondedDevices().size(); }
        catch (RuntimeException ignored) {}
        try {
            if (registered && profile != null) {
                java.util.List<BluetoothDevice> devices = profile.getConnectedDevices();
                connected = devices.size();
                if (connected == 0) host = null;
                else if (host == null || !devices.contains(host)) host = devices.get(0);
            }
        } catch (RuntimeException error) {
            Diagnostics.event("HID", "HOST_STATE_ERROR", -1);
        }
        Diagnostics.event("HID_STATE", "REGISTERED=" + registered + " BONDED=" + paired
                + " CONNECTED=" + connected + " VISIBILITY=" + visible, -1);
        if (pendingBond != null) {
            try {
                int state = pendingBond.getBondState();
                if (state == BluetoothDevice.BOND_BONDED) {
                    pendingBond = null;
                    Diagnostics.event("HID_PAIR", "BONDED_ON_CHECK", -1);
                    if (registered && host == null) return "Paired · Connect paired host";
                } else if (state == BluetoothDevice.BOND_BONDING) {
                    return "Confirm pairing on devices";
                }
            } catch (RuntimeException ignored) {}
        }
        if (!registered) return "HID not registered · Retry HID";
        if (host != null) return reportMode ? "HID connected" : "HID boot mode unsupported";
        if ("DISCOVERABLE".equals(visible)) return "HID ready · visible to hosts";
        return "HID ready · " + (paired >= 0 ? paired + " bonded" : "not connected");
    }

    public synchronized boolean isRegistered() { return registered && !closed; }

    /** Avoid running inquiry while we're using the HID transport. */
    public synchronized boolean hasConnectedHost() {
        if (profile != null && registered) {
            try {
                if (!profile.getConnectedDevices().isEmpty()) return true;
            } catch (RuntimeException ignored) {}
        }
        return host != null;
    }

    /** Pair only the explicit user-selected device, using Android's system confirmation UI. */
    public synchronized String pair(BluetoothDevice selected) throws IOException {
        if (closed || !foreground) throw new IOException("Remote inactive; retry.");
        if (adapter == null || !adapter.isEnabled()) throw new IOException("Enable Bluetooth first.");
        // The inquiry must have ended before bonding. Do not stop a scan owned by another app.
        if (adapter.isDiscovering()) throw new IOException("Bluetooth inquiry still running; retry shortly.");
        if (hasConnectedHost()) throw new IOException("Disconnect current HID host first.");
        if (selected.getType() == BluetoothDevice.DEVICE_TYPE_LE)
            throw new IOException("BLE-only device; Classic HID host needed.");
        if (selected.getBondState() == BluetoothDevice.BOND_BONDED) {
            Diagnostics.event("HID_PAIR", "ALREADY_BONDED", -1);
            return "Paired · Connect paired host";
        }
        if (pendingBond != null && !pendingBond.equals(selected)
                && pendingBond.getBondState() == BluetoothDevice.BOND_BONDING)
            throw new IOException("Another pairing is in progress.");
        if (selected.getBondState() == BluetoothDevice.BOND_BONDING) {
            pendingBond = selected;
            return "Confirm pairing on devices";
        }
        pendingBond = selected;
        long started = Diagnostics.now();
        Diagnostics.event("HID_PAIR", "REQUEST", -1);
        try {
            if (!selected.createBond()) {
                pendingBond = null;
                Diagnostics.event("HID_PAIR", "REJECTED", -1);
                throw new IOException("Bluetooth pairing rejected by stack.");
            }
            Diagnostics.event("HID_PAIR", "ACCEPTED", -1);
            return "Confirm pairing on devices";
        } catch (RuntimeException error) {
            pendingBond = null;
            Diagnostics.failure("HID_PAIR", error, started);
            throw error;
        }
    }

    private final BluetoothHidDevice.Callback callback = new BluetoothHidDevice.Callback() {
        @Override public void onAppStatusChanged(BluetoothDevice pluggedDevice, boolean active) {
            synchronized (HidBackend.this) {
                if (closed) return;
                registering = false;
                registered = active;
                if (!active) host = null;
                reportMode = true;
                Diagnostics.event("HID_REGISTER", active ? "OK" : "UNREGISTERED",
                        active ? Diagnostics.now() - registerStart : -1);
                update(active ? "HID ready · pair from TV" : "HID inactive · Retry", active ? "READY" : "INACTIVE");
                try {
                    if (active && pluggedDevice != null && profile != null
                            && profile.getConnectionState(pluggedDevice) == BluetoothProfile.STATE_CONNECTED) {
                        host = pluggedDevice;
                        update("HID connected", "CONNECTED");
                    }
                } catch (RuntimeException error) {
                    Diagnostics.event("HID", "HOST_STATE_ERROR", -1);
                }
                if (active) {
                    status.accept(checkState());
                } else if (foreground && retryAfterResume) {
                    // Android may deliver the background unregistration after we return
                    // from the discoverability dialog. Retry once, not in a polling loop.
                    retryAfterResume = false;
                    Diagnostics.event("HID", "RESUME_REGISTER_RETRY", -1);
                    register();
                }
            }
        }
        @Override public void onConnectionStateChanged(BluetoothDevice device, int state) {
            synchronized (HidBackend.this) {
                if (closed) return;
                Diagnostics.event("HID_CONNECTION_STATE", "STATE=" + state + " REGISTERED=" + registered, -1);
                if (!registered) return;
                if (state == BluetoothProfile.STATE_CONNECTED) {
                    host = device;
                    update(reportMode ? "HID connected" : "HID boot mode unsupported", "CONNECTED");
                } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                    if (device.equals(host)) { host = null; reportMode = true; }
                    update(host == null ? "HID disconnected" : "HID connected", "DISCONNECTED");
                } else if (state == BluetoothProfile.STATE_CONNECTING) {
                    update("HID connecting…", "CONNECTING");
                }
            }
        }
        @Override public void onSetProtocol(BluetoothDevice device, byte protocol) {
            synchronized (HidBackend.this) {
                if (closed) return;
                reportMode = protocol == BluetoothHidDevice.PROTOCOL_REPORT_MODE;
                Diagnostics.event("HID_PROTOCOL", "MODE=" + (protocol & 255), -1);
                if (!reportMode) update("HID boot mode unsupported", "BOOT_MODE");
            }
        }
        @Override public void onGetReport(BluetoothDevice device, byte type, byte id, int bufferSize) {
            synchronized (HidBackend.this) {
                if (closed || profile == null || !registered || !reportMode) return;
                int report = id & 255;
                try {
                    if (type == BluetoothHidDevice.REPORT_TYPE_INPUT
                            && (report == HidReports.KEYBOARD || report == HidReports.CONSUMER)) {
                        byte[] zeros = new byte[report == HidReports.KEYBOARD ? 8 : 2];
                        if (bufferSize == 0 || bufferSize == zeros.length)
                            profile.replyReport(device, type, id, zeros);
                        else profile.reportError(device, BluetoothHidDevice.ERROR_RSP_INVALID_PARAM);
                    } else profile.reportError(device, BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID);
                } catch (RuntimeException error) {
                    Diagnostics.event("HID", "GET_REPORT_ERROR", -1);
                }
            }
        }
    };
    private final BluetoothProfile.ServiceListener listener = new BluetoothProfile.ServiceListener() {
        @Override public void onServiceConnected(int id, BluetoothProfile proxy) {
            synchronized (HidBackend.this) {
                requesting = false;
                if (closed) { adapter.closeProfileProxy(id, proxy); return; }
                profile = (BluetoothHidDevice) proxy;
                register();
            }
        }
        @Override public void onServiceDisconnected(int id) {
            synchronized (HidBackend.this) {
                profile = null; host = null; registered = false; registering = false; requesting = false;
                if (!closed) update("HID service lost · Retry", "SERVICE_LOST");
            }
        }
    };
    public synchronized void open() {
        if (closed) return;
        foreground = true;
        observe();
        Diagnostics.event("HID", "FOREGROUND", -1);
        if (registered) {
            status.accept(checkState());
            return;
        }
        if (requesting || registering) return;
        try {
            if (adapter == null || !adapter.isEnabled()) { update("Enable Bluetooth first", "ADAPTER_OFF"); return; }
            if (profile != null) {
                retryAfterResume = false;
                register();
                return;
            }
            requesting = true;
            if (!adapter.getProfileProxy(context, listener, BluetoothProfile.HID_DEVICE)) {
                requesting = false;
                update("HID profile unavailable", "PROFILE_REJECTED");
            } else update("Requesting HID profile…", "PROFILE_REQUEST");
        } catch (RuntimeException error) {
            requesting = false;
            update("HID unavailable · check permissions", "PROFILE_ERROR");
        }
    }
    private void register() {
        if (profile == null || registering || registered || closed || !foreground) return;
        registerStart = Diagnostics.now();
        try {
            registering = true;
            BluetoothHidDeviceAppSdpSettings sdp = new BluetoothHidDeviceAppSdpSettings(
                    "REmote Watch", "Keyboard and media remote", "REmote Watch",
                    BluetoothHidDevice.SUBCLASS1_KEYBOARD, HidReports.descriptor());
            if (!profile.registerApp(sdp, null, null, context.getMainExecutor(), callback)) {
                registering = false;
                update("HID registration rejected", "REGISTER_REJECTED");
            } else update("Registering HID…", "REGISTER_REQUEST");
        } catch (RuntimeException error) {
            registering = false;
            update("HID registration failed", "REGISTER_ERROR");
        }
    }
    public synchronized Set<BluetoothDevice> bonded() throws IOException {
        if (adapter == null || !adapter.isEnabled()) throw new IOException("Enable Bluetooth first.");
        Set<BluetoothDevice> devices = adapter.getBondedDevices();
        Diagnostics.event("HID_BONDED_LIST", "COUNT=" + devices.size(), -1);
        return devices;
    }
    public synchronized void connect(BluetoothDevice selected) throws IOException {
        Diagnostics.event("HID_CONNECT", "REQUEST", -1);
        if (!foreground || !registered || profile == null) {
            Diagnostics.event("HID_CONNECT", "NOT_REGISTERED", -1);
            throw new IOException("HID not ready. Retry.");
        }
        if (host != null && !host.equals(selected)) {
            Diagnostics.event("HID_CONNECT", "OTHER_HOST", -1);
            throw new IOException("Disconnect current HID host first.");
        }
        if (selected.getBondState() != BluetoothDevice.BOND_BONDED) {
            Diagnostics.event("HID_CONNECT", "NOT_BONDED", -1);
            throw new IOException("Pair the Bluetooth host first.");
        }
        if (profile.getConnectionState(selected) == BluetoothProfile.STATE_CONNECTED) {
            host = selected;
            update("HID connected", "ALREADY_CONNECTED");
            return;
        }
        if (!profile.connect(selected)) {
            Diagnostics.event("HID_CONNECT", "REJECTED", -1);
            throw new IOException("HID connect rejected by stack.");
        }
        Diagnostics.event("HID_CONNECT", "ACCEPTED", -1);
        update("HID connecting…", "CONNECT_REQUEST");
    }
    public synchronized void disconnect() throws IOException {
        if (profile != null && host != null && !profile.disconnect(host))
            throw new IOException("HID disconnect rejected.");
    }
    /** System may unregister while discoverability / other apps are foreground. */
    public synchronized void suspend() {
        foreground = false;
        if (registered || registering) retryAfterResume = true;
        Diagnostics.event("HID", "BACKGROUND", -1);
    }
    public synchronized void close() {
        closed = true;
        foreground = false;
        if (receiverRegistered) {
            try { context.unregisterReceiver(observer); } catch (RuntimeException ignored) {}
            receiverRegistered = false;
        }
        host = null;
        pendingBond = null;
        if (profile != null) {
            try { profile.unregisterApp(); } catch (RuntimeException ignored) {}
            try { adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, profile); } catch (RuntimeException ignored) {}
        }
        profile = null;
        registered = false;
        Diagnostics.event("HID", "CLOSED", -1);
    }
    @Override public String name() { return "Bluetooth HID"; }
    @Override public Set<RemoteKey> capabilities() { return EnumSet.allOf(RemoteKey.class); }
    @Override public synchronized void ping() throws IOException {
        if (closed || !foreground || !registered || host == null || profile == null)
            throw new IOException("HID host not connected.");
        if (!reportMode) throw new IOException("Host selected unsupported HID boot mode.");
    }
    @Override public synchronized void press(RemoteKey key) throws Exception {
        ping();
        HidReports.Report report = HidReports.forKey(key);
        BluetoothHidDevice current = profile;
        BluetoothDevice target = host;
        if (!current.sendReport(target, report.id, report.press)) throw new IOException("HID press rejected.");
        boolean released = false;
        try { Thread.sleep(30); }
        finally { released = current.sendReport(target, report.id, report.release()); }
        if (!released) throw new IOException("HID release rejected; reconnect host.");
    }
}
