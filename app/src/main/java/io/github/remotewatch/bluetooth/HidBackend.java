package io.github.remotewatch.bluetooth;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.os.ParcelUuid;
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
    // Keep an anonymous timeline for the most recent selected/observed HID link.
    private BluetoothDevice tracePeer;
    private long attemptStarted = -1, connectedSince = -1;
    private int attemptNumber, controlRequests;
    private boolean localDisconnectRequested;
    private boolean closed, foreground, requesting, registering, registered;
    private long registerStart;
    private boolean reportMode = true;
    private HidReports.Mode mode;
    // Do not register the next descriptor until Android confirms unregistration.
    private HidReports.Mode pendingMode;
    private byte keyboardLeds;
    private final android.os.Handler switchHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable switchTimeout = this::onSwitchTimeout;
    private synchronized void onSwitchTimeout() {
        if (!closed && pendingMode != null) {
            Diagnostics.event("HID_PROFILE", "SWITCH_CALLBACK_TIMEOUT NEXT=" + pendingMode.name(), -1);
            status.accept("Profile switch pending · Retry HID");
        }
    }
    private boolean receiverRegistered, retryAfterResume;

    public HidBackend(Context context, HidReports.Mode mode, Consumer<String> status) {
        this.context = context.getApplicationContext();
        BluetoothManager manager = this.context.getSystemService(BluetoothManager.class);
        adapter = manager == null ? null : manager.getAdapter();
        this.status = status;
        this.mode = mode;
    }
    private void update(String message, String event) {
        Diagnostics.event("HID", event, -1);
        status.accept(message);
    }
    private void beginTrace(BluetoothDevice peer, String source) {
        tracePeer = peer;
        attemptStarted = Diagnostics.now();
        connectedSince = -1;
        localDisconnectRequested = false;
        controlRequests = 0;
        attemptNumber++;
        Diagnostics.event("HID_LINK", "ATTEMPT=" + attemptNumber + " SOURCE=" + source
                + " PROFILE=" + mode.name(), -1);
    }

    private boolean samePeer(BluetoothDevice peer) {
        return peer != null && peer.equals(tracePeer);
    }

    private void ensureTrace(BluetoothDevice peer, String source) {
        if (!samePeer(peer) || attemptStarted < 0) beginTrace(peer, source);
    }

    private String flags() {
        return " ATTEMPT=" + attemptNumber + " FOREGROUND=" + foreground
                + " REGISTERED=" + registered + " REPORT_MODE=" + reportMode
                + " PROFILE=" + mode.name();
    }

    private void traceConnected(BluetoothDevice peer, String source) {
        ensureTrace(peer, source);
        if (connectedSince < 0) {
            connectedSince = Diagnostics.now();
            Diagnostics.event("HID_LINK", "CONNECTED" + flags() + " SOURCE=" + source
                    + " CONNECT_MS=" + (connectedSince - attemptStarted), -1);
        }
    }

    private void traceEnded(String event) {
        if (attemptStarted < 0) return;
        long now = Diagnostics.now();
        Diagnostics.event("HID_LINK", event + flags()
                + " ATTEMPT_MS=" + (now - attemptStarted)
                + " CONNECTED_MS=" + (connectedSince < 0 ? -1 : now - connectedSince)
                + " LOCAL_DISCONNECT_REQUEST=" + localDisconnectRequested
                + " CONTROL_RX=" + controlRequests, -1);
        attemptStarted = -1;
        connectedSince = -1;
        localDisconnectRequested = false;
    }

    private void traceControl(BluetoothDevice peer, String event, String details) {
        if (samePeer(peer) && attemptStarted >= 0) controlRequests++;
        Diagnostics.event("HID_CONTROL", event + flags() + " MATCH=" + samePeer(peer)
                + " " + details, -1);
    }

    /** Cached remote SDP metadata only. Missing UUIDs do not rule out HID Host support. */
    private void tracePeerMetadata(BluetoothDevice peer) {
        if (!Diagnostics.enabled()) return;
        try {
            BluetoothClass clazz = peer.getBluetoothClass();
            ParcelUuid[] uuids = peer.getUuids();
            boolean hidService = false, audioSink = false, audioSource = false;
            if (uuids != null) {
                for (ParcelUuid uuid : uuids) {
                    if (uuid == null) continue;
                    String value = uuid.toString();
                    hidService |= "00001124-0000-1000-8000-00805f9b34fb".equalsIgnoreCase(value);
                    audioSink |= "0000110b-0000-1000-8000-00805f9b34fb".equalsIgnoreCase(value);
                    audioSource |= "0000110a-0000-1000-8000-00805f9b34fb".equalsIgnoreCase(value);
                }
            }
            Diagnostics.event("HID_PEER", "CLASS=" + (clazz == null ? -1 : clazz.getDeviceClass())
                    + " TYPE=" + peer.getType() + " BOND=" + bondState(peer.getBondState())
                    + " CACHED_UUID_COUNT=" + (uuids == null ? -1 : uuids.length)
                    + " HID_SERVICE=" + hidService + " AUDIO_SINK=" + audioSink
                    + " AUDIO_SOURCE=" + audioSource, -1);
        } catch (RuntimeException error) {
            Diagnostics.event("HID_PEER", "METADATA_UNAVAILABLE", -1);
        }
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
            } else if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)
                    || BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)
                    || BluetoothDevice.ACTION_ACL_DISCONNECT_REQUESTED.equals(action)) {
                synchronized (HidBackend.this) {
                    if (closed) return;
                    try {
                        BluetoothDevice changed = BluetoothHostDiscovery.deviceFrom(intent);
                        if (!samePeer(changed) && (changed == null || !changed.equals(pendingBond))) return;
                        String event = BluetoothDevice.ACTION_ACL_CONNECTED.equals(action) ? "CONNECTED"
                                : BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action) ? "DISCONNECTED"
                                : "DISCONNECT_REQUESTED";
                        Diagnostics.event("HID_ACL", event + flags(), -1);
                    } catch (RuntimeException ignored) {}
                }
            }
        }
    };

    private void observe() {
        if (receiverRegistered) return;
        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        filter.addAction(BluetoothAdapter.ACTION_SCAN_MODE_CHANGED);
        filter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECT_REQUESTED);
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
                if (connected == 0) {
                    if (host != null) traceEnded("DISCONNECTED_ON_CHECK");
                    host = null;
                } else if (host == null || !devices.contains(host)) {
                    host = devices.get(0);
                    traceConnected(host, "STATE_QUERY");
                }
            }
        } catch (RuntimeException error) {
            Diagnostics.event("HID", "HOST_STATE_ERROR", -1);
        }
        Diagnostics.event("HID_STATE", "REGISTERED=" + registered + " BONDED=" + paired
                + " CONNECTED=" + connected + " VISIBILITY=" + visible + " PROFILE=" + mode.name(), -1);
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
        if (pendingMode != null) return "Switching HID profile…";
        if (!registered) return "HID not registered · Retry HID";
        if (host != null) return connectedStatus();
        if ("DISCOVERABLE".equals(visible)) return "HID ready · visible to hosts";
        return "HID ready · " + (paired >= 0 ? paired + " bonded" : "not connected");
    }

    private String connectedStatus() {
        return reportMode ? "HID connected" : mode.supportsBoot()
                ? "HID connected · Boot" : "HID boot mode unsupported";
    }

    public synchronized boolean isRegistered() { return registered && !closed && pendingMode == null; }

    /** Explicit profile change; never remove a bond or change the adapter's global identity. */
    public synchronized void selectMode(HidReports.Mode next) throws IOException {
        if (closed || !foreground) throw new IOException("Remote inactive; reopen and retry.");
        if (pendingMode != null || registering || requesting)
            throw new IOException("Profile change pending; wait or Retry HID.");
        if (next == mode) return;
        // Don't interrupt an existing connection, inquiry or system pairing.
        if (pendingBond != null && pendingBond.getBondState() == BluetoothDevice.BOND_BONDING)
            throw new IOException("Finish system pairing first.");
        if (hasConnectedHost() || (profile != null && !profile.getDevicesMatchingConnectionStates(
                new int[]{BluetoothProfile.STATE_CONNECTING, BluetoothProfile.STATE_DISCONNECTING,
                        BluetoothProfile.STATE_CONNECTED}).isEmpty()))
            throw new IOException("Disconnect host before changing profile.");
        if (adapter != null && adapter.isDiscovering())
            throw new IOException("Wait for Bluetooth scan to finish.");
        if (registered && profile != null) {
            pendingMode = next;
            Diagnostics.event("HID_PROFILE", "SWITCH_REQUEST FROM=" + mode.name() + " TO=" + next.name(), -1);
            try {
                if (!profile.unregisterApp()) throw new IOException("Profile switch rejected; Retry HID.");
            } catch (IOException | RuntimeException error) {
                pendingMode = null;
                throw error;
            }
            traceEnded("PROFILE_SWITCH");
            registered = false;
            host = null;
            status.accept("Switching HID profile…");
            switchHandler.postDelayed(switchTimeout, 5000L);
        } else {
            mode = next;
            reportMode = true;
            keyboardLeds = 0;
            Diagnostics.event("HID_PROFILE", "SELECTED=" + mode.name(), -1);
            open();
        }
    }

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
        if (!isRegistered()) throw new IOException("HID profile not ready. Retry.");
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
                if (pendingMode != null) {
                    if (active) return; // still the old registration
                    switchHandler.removeCallbacks(switchTimeout);
                    mode = pendingMode;
                    pendingMode = null;
                    registering = false;
                    registered = false;
                    host = null;
                    reportMode = true;
                    keyboardLeds = 0;
                    retryAfterResume = false;
                    Diagnostics.event("HID_PROFILE", "SELECTED=" + mode.name(), -1);
                    if (foreground) register();
                    return;
                }
                registering = false;
                if (!active) {
                    traceEnded("APP_UNREGISTERED");
                    host = null;
                }
                registered = active;
                reportMode = true;
                keyboardLeds = 0;
                Diagnostics.event("HID_APP_STATUS", "ACTIVE=" + active + " PLUGGED=" + (pluggedDevice != null)
                        + " FOREGROUND=" + foreground + " PROFILE=" + mode.name(), -1);
                Diagnostics.event("HID_REGISTER", active ? "OK" : "UNREGISTERED",
                        active ? Diagnostics.now() - registerStart : -1);
                update(active ? "HID ready · pair from TV" : "HID inactive · Retry", active ? "READY" : "INACTIVE");
                try {
                    if (active && pluggedDevice != null && profile != null
                            && profile.getConnectionState(pluggedDevice) == BluetoothProfile.STATE_CONNECTED) {
                        host = pluggedDevice;
                        traceConnected(pluggedDevice, "APP_STATUS");
                        update(connectedStatus(), "CONNECTED");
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
                Diagnostics.event("HID_CONNECTION_STATE", "STATE=" + state + flags()
                        + " MATCH=" + samePeer(device), -1);
                if (!registered) return;
                if (state == BluetoothProfile.STATE_CONNECTED) {
                    traceConnected(device, "CALLBACK");
                    host = device;
                    update(connectedStatus(), "CONNECTED");
                } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                    if (samePeer(device)) {
                        traceEnded("DISCONNECTED");
                        tracePeerMetadata(device);
                    }
                    if (device.equals(host)) { host = null; reportMode = true; keyboardLeds = 0; }
                    update(host == null ? "HID disconnected" : "HID connected", "DISCONNECTED");
                } else if (state == BluetoothProfile.STATE_CONNECTING) {
                    ensureTrace(device, "HOST_OR_STACK");
                    update("HID connecting…", "CONNECTING");
                } else if (state == BluetoothProfile.STATE_DISCONNECTING) {
                    Diagnostics.event("HID_LINK", "DISCONNECTING" + flags()
                            + " LOCAL_DISCONNECT_REQUEST=" + localDisconnectRequested, -1);
                }
            }
        }
        @Override public void onSetProtocol(BluetoothDevice device, byte protocol) {
            synchronized (HidBackend.this) {
                if (closed || pendingMode != null) return;
                reportMode = protocol == BluetoothHidDevice.PROTOCOL_REPORT_MODE;
                keyboardLeds = 0;
                traceControl(device, "SET_PROTOCOL", "MODE=" + (protocol & 255));
                Diagnostics.event("HID_PROTOCOL", "MODE=" + (protocol & 255), -1);
                if (!reportMode) update(mode.supportsBoot() ? "HID boot mode" : "HID boot mode unsupported", "BOOT_MODE");
                else if (mode != HidReports.Mode.STANDARD) update("HID report mode", "REPORT_MODE");
            }
        }
        @Override public void onGetReport(BluetoothDevice device, byte type, byte id, int bufferSize) {
            synchronized (HidBackend.this) {
                if (closed) return;
                traceControl(device, "GET_REPORT", "TYPE=" + (type & 255) + " ID=" + (id & 255)
                        + " SIZE=" + bufferSize);
                if (profile == null || !registered || pendingMode != null || (!reportMode && !mode.supportsBoot())) {
                    Diagnostics.event("HID_GET_REPORT", "IGNORED" + flags(), -1);
                    return;
                }
                int report = id & 255;
                try {
                    if (mode != HidReports.Mode.STANDARD) {
                        byte[] value = type == BluetoothHidDevice.REPORT_TYPE_INPUT
                                ? HidReports.neutralInput(mode, reportMode, report)
                                : type == BluetoothHidDevice.REPORT_TYPE_OUTPUT
                                && HidReports.keyboardOutput(mode, reportMode, report)
                                ? new byte[]{keyboardLeds} : null;
                        if (value == null) {
                            boolean accepted = profile.reportError(device, BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID);
                            Diagnostics.event("HID_GET_REPORT", "INVALID_ID_ACCEPTED=" + accepted + flags(), -1);
                        } else if (bufferSize != 0 && bufferSize < value.length) {
                            boolean accepted = profile.reportError(device, BluetoothHidDevice.ERROR_RSP_INVALID_PARAM);
                            Diagnostics.event("HID_GET_REPORT", "INVALID_PARAM_ACCEPTED=" + accepted + flags(), -1);
                        } else {
                            boolean accepted = profile.replyReport(device, type, id, value);
                            Diagnostics.event("HID_GET_REPORT", "REPLY_ACCEPTED=" + accepted + " SIZE=" + value.length + flags(), -1);
                        }
                        return;
                    }
                    // Preserve the original standard profile reply behavior.
                    if (type == BluetoothHidDevice.REPORT_TYPE_INPUT
                            && (report == HidReports.KEYBOARD || report == HidReports.CONSUMER)) {
                        byte[] zeros = new byte[report == HidReports.KEYBOARD ? 8 : 2];
                        if (bufferSize == 0 || bufferSize == zeros.length) {
                            boolean accepted = profile.replyReport(device, type, id, zeros);
                            Diagnostics.event("HID_GET_REPORT", "REPLY_ACCEPTED=" + accepted + " SIZE=" + zeros.length, -1);
                        } else {
                            boolean accepted = profile.reportError(device, BluetoothHidDevice.ERROR_RSP_INVALID_PARAM);
                            Diagnostics.event("HID_GET_REPORT", "INVALID_PARAM_ACCEPTED=" + accepted, -1);
                        }
                    } else {
                        boolean accepted = profile.reportError(device, BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID);
                        Diagnostics.event("HID_GET_REPORT", "INVALID_ID_ACCEPTED=" + accepted, -1);
                    }
                } catch (RuntimeException error) {
                    Diagnostics.event("HID", "GET_REPORT_ERROR", -1);
                }
            }
        }
        @Override public void onSetReport(BluetoothDevice device, byte type, byte id, byte[] data) {
            synchronized (HidBackend.this) {
                if (closed) return;
                traceControl(device, "SET_REPORT", "TYPE=" + (type & 255) + " ID=" + (id & 255)
                        + " SIZE=" + (data == null ? -1 : data.length));
                if (mode == HidReports.Mode.STANDARD || pendingMode != null || profile == null || !registered)
                    return; // Preserve original standard-profile behavior.
                byte result = BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID;
                if (type == BluetoothHidDevice.REPORT_TYPE_OUTPUT
                        && HidReports.keyboardOutput(mode, reportMode, id & 255)) {
                    if (data != null && data.length == 1) {
                        keyboardLeds = (byte) (data[0] & 0x1f);
                        result = BluetoothHidDevice.ERROR_RSP_SUCCESS;
                    } else result = BluetoothHidDevice.ERROR_RSP_INVALID_PARAM;
                }
                try {
                    boolean accepted = profile.reportError(device, result);
                    Diagnostics.event("HID_SET_REPORT", "RESULT=" + (result & 255) + " ACCEPTED=" + accepted + flags(), -1);
                } catch (RuntimeException error) {
                    Diagnostics.event("HID_SET_REPORT", "ERROR" + flags(), -1);
                }
            }
        }
        @Override public void onInterruptData(BluetoothDevice device, byte id, byte[] data) {
            synchronized (HidBackend.this) {
                if (closed) return;
                traceControl(device, "INTERRUPT_DATA", "ID=" + (id & 255)
                        + " SIZE=" + (data == null ? -1 : data.length));
                if (pendingMode == null && registered && HidReports.keyboardOutput(mode, reportMode, id & 255)
                        && data != null && data.length == 1) {
                    keyboardLeds = (byte) (data[0] & 0x1f);
                    Diagnostics.event("HID_OUTPUT", "LED_REPORT_ACCEPTED" + flags(), -1);
                }
            }
        }
        @Override public void onVirtualCableUnplug(BluetoothDevice device) {
            synchronized (HidBackend.this) {
                if (closed) return;
                traceControl(device, "VIRTUAL_CABLE_UNPLUG", "OBSERVED");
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
                traceEnded("PROFILE_SERVICE_LOST");
                switchHandler.removeCallbacks(switchTimeout);
                if (pendingMode != null) { mode = pendingMode; pendingMode = null; }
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
        if (requesting || registering || pendingMode != null) return;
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
        if (profile == null || registering || registered || pendingMode != null || closed || !foreground) return;
        registerStart = Diagnostics.now();
        try {
            registering = true;
            byte[] descriptor = HidReports.descriptor(mode);
            byte subclass = switch (mode) {
                case GAMEPAD -> BluetoothHidDevice.SUBCLASS2_GAMEPAD;
                case MEDIA_REMOTE -> BluetoothHidDevice.SUBCLASS2_REMOTE_CONTROL;
                default -> BluetoothHidDevice.SUBCLASS1_KEYBOARD;
            };
            String name = mode == HidReports.Mode.STANDARD ? "REmote Watch"
                    : "REmote Watch " + mode.label;
            String description = switch (mode) {
                case STANDARD -> "Keyboard and media remote";
                case KEYBOARD_ONLY -> "Keyboard remote";
                case BOOT_KEYBOARD -> "Boot keyboard remote";
                case GAMEPAD -> "Gamepad remote";
                case MEDIA_REMOTE -> "Consumer control remote";
            };
            Diagnostics.event("HID_PROFILE", "REGISTER PROFILE=" + mode.name()
                    + " SUBCLASS=" + (subclass & 255) + " DESCRIPTOR_BYTES=" + descriptor.length, -1);
            BluetoothHidDeviceAppSdpSettings sdp = new BluetoothHidDeviceAppSdpSettings(
                    name, description, "REmote Watch", subclass, descriptor);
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
        if (!foreground || !registered || pendingMode != null || profile == null) {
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
            traceConnected(selected, "ALREADY_CONNECTED");
            tracePeerMetadata(selected);
            update(connectedStatus(), "ALREADY_CONNECTED");
            return;
        }
        if (attemptStarted >= 0) traceEnded("NEW_CONNECT_REQUEST");
        beginTrace(selected, "USER_CONNECT");
        tracePeerMetadata(selected);
        if (!profile.connect(selected)) {
            traceEnded("CONNECT_REJECTED");
            Diagnostics.event("HID_CONNECT", "REJECTED", -1);
            throw new IOException("HID connect rejected by stack.");
        }
        Diagnostics.event("HID_CONNECT", "ACCEPTED", -1);
        update("HID connecting…", "CONNECT_REQUEST");
    }
    public synchronized void disconnect() throws IOException {
        if (profile == null || host == null) {
            Diagnostics.event("HID_DISCONNECT", "NO_HOST", -1);
            return;
        }
        localDisconnectRequested = true;
        Diagnostics.event("HID_DISCONNECT", "USER_REQUEST" + flags(), -1);
        if (!profile.disconnect(host)) {
            localDisconnectRequested = false;
            Diagnostics.event("HID_DISCONNECT", "REJECTED", -1);
            throw new IOException("HID disconnect rejected.");
        }
        Diagnostics.event("HID_DISCONNECT", "ACCEPTED", -1);
    }
    /** System may unregister while discoverability / other apps are foreground. */
    public synchronized void suspend() {
        foreground = false;
        if (registered || registering) retryAfterResume = true;
        Diagnostics.event("HID", "BACKGROUND" + flags(), -1);
    }
    public synchronized void close() {
        traceEnded("BACKEND_CLOSED");
        switchHandler.removeCallbacks(switchTimeout);
        closed = true;
        foreground = false;
        if (receiverRegistered) {
            try { context.unregisterReceiver(observer); } catch (RuntimeException ignored) {}
            receiverRegistered = false;
        }
        host = null;
        tracePeer = null;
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
    @Override public synchronized Set<RemoteKey> capabilities() { return mode.capabilities(); }
    @Override public synchronized void ping() throws IOException {
        if (closed || !foreground || !registered || host == null || profile == null) {
            Diagnostics.event("HID_KEY_BLOCKED", "CLOSED=" + closed + " HOST_PRESENT=" + (host != null)
                    + " PROFILE_PRESENT=" + (profile != null) + flags(), -1);
            throw new IOException("HID host not connected.");
        }
        if (!reportMode && !mode.supportsBoot()) {
            Diagnostics.event("HID_KEY_BLOCKED", "BOOT_MODE" + flags(), -1);
            throw new IOException("Host selected unsupported HID boot mode.");
        }
    }
    @Override public synchronized void press(RemoteKey key) throws Exception {
        ping();
        if (!mode.capabilities().contains(key)) throw new IOException("Key unavailable in this HID profile.");
        HidReports.Report report = HidReports.forKey(mode, reportMode, key);
        BluetoothHidDevice current = profile;
        BluetoothDevice target = host;
        if (!current.sendReport(target, report.id, report.press)) {
            Diagnostics.event("HID_REPORT", "PRESS_REJECTED ID=" + report.id + flags(), -1);
            throw new IOException("HID press rejected.");
        }
        boolean released = false;
        try { Thread.sleep(30); }
        finally { released = current.sendReport(target, report.id, report.release()); }
        if (!released) {
            Diagnostics.event("HID_REPORT", "RELEASE_REJECTED ID=" + report.id + flags(), -1);
            throw new IOException("HID release rejected; reconnect host.");
        }
    }
}
