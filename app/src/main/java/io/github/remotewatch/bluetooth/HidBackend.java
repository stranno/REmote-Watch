package io.github.remotewatch.bluetooth;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHidDevice;
import android.bluetooth.BluetoothHidDeviceAppSdpSettings;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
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
    private boolean closed, foreground, requesting, registering, registered;
    private long registerStart;
    private boolean reportMode = true;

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
            }
        }
        @Override public void onConnectionStateChanged(BluetoothDevice device, int state) {
            synchronized (HidBackend.this) {
                if (closed || !registered) return;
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
        if (requesting || registering || registered) return;
        try {
            if (adapter == null || !adapter.isEnabled()) { update("Enable Bluetooth first", "ADAPTER_OFF"); return; }
            if (profile != null) { register(); return; }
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
        return adapter.getBondedDevices();
    }
    public synchronized void connect(BluetoothDevice selected) throws IOException {
        if (!foreground || !registered || profile == null) throw new IOException("HID not ready. Retry.");
        if (host != null && !host.equals(selected)) throw new IOException("Disconnect current HID host first.");
        if (!profile.connect(selected)) throw new IOException("HID connect rejected by stack.");
        update("HID connecting…", "CONNECT_REQUEST");
    }
    public synchronized void disconnect() throws IOException {
        if (profile != null && host != null && !profile.disconnect(host))
            throw new IOException("HID disconnect rejected.");
    }
    /** System may unregister while discoverability / other apps are foreground. */
    public synchronized void suspend() {
        foreground = false;
        Diagnostics.event("HID", "BACKGROUND", -1);
    }
    public synchronized void close() {
        closed = true;
        foreground = false;
        host = null;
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
