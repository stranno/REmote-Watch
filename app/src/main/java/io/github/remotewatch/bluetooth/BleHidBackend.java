package io.github.remotewatch.bluetooth;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothStatusCodes;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.Context;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import io.github.remotewatch.core.BleHidProtocol;
import io.github.remotewatch.core.Diagnostics;
import io.github.remotewatch.core.HidReports;
import io.github.remotewatch.core.RemoteBackend;
import io.github.remotewatch.core.RemoteKey;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * An experimental, one-host BLE HID peripheral (HOGP), independent of Classic HID.
 * No global Bluetooth adapter name/class changes and no automatic bonding.
 * Android enforces encrypted attribute access. A bonded host must also be explicitly
 * approved on the watch before any input reports are sent.
 */
public final class BleHidBackend implements RemoteBackend {
    private static final long ADVERTISE_MS = 120_000L, BACKGROUND_GRACE_MS = 30_000L,
            NOTIFY_WAIT_MS = 1200L;
    private static final int READ = BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED;
    private static final int WRITE = BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED;
    // ATT Application Errors not represented by public Android constants.
    private static final int REQUEST_NOT_SUPPORTED = 0x06, INVALID_LENGTH = 0x0d;
    private final Context context;
    private final BluetoothManager manager;
    private final BluetoothAdapter adapter;
    private final Consumer<String> status;
    private final Handler timer = new Handler(Looper.getMainLooper());
    private final ArrayDeque<BluetoothGattService> serviceQueue = new ArrayDeque<>();
    private BluetoothGattServer server;
    private BluetoothGattServerCallback callback;
    private BluetoothLeAdvertiser advertiser;
    private AdvertiseCallback advertising;
    private BluetoothGattCharacteristic input;
    private BluetoothDevice host, approved;
    private boolean foreground, disposed, ready, subscribed, suspended, waitingNotification;
    private int mtu = 23, notificationResult = -1;
    private byte[] lastInput = BleHidProtocol.neutral();
    private UUID adding;
    private long connectedAt = -1;
    private final Runnable advertiseExpiry = this::expireAdvertisement;
    private final Runnable backgroundExpiry = this::expireBackground;
    private final Runnable setupExpiry = this::expireSetup;

    public BleHidBackend(Context context, Consumer<String> status) {
        this.context = context.getApplicationContext();
        manager = this.context.getSystemService(BluetoothManager.class);
        adapter = manager == null ? null : manager.getAdapter();
        this.status = status;
    }

    private void update(String message, String event) {
        Diagnostics.event("BLE_HID", event, -1);
        status.accept(message);
    }

    /** Explicit entry or resume, never a service or process-wide advertising mode. */
    public synchronized void open() {
        if (disposed) return;
        foreground = true;
        timer.removeCallbacks(backgroundExpiry);
        if (server != null) {
            if (ready && host == null && advertising == null) advertise();
            else status.accept(checkState());
            return;
        }
        try {
            if (manager == null || adapter == null || !adapter.isEnabled()) {
                update("Enable Bluetooth first", "ADAPTER_OFF"); return;
            }
            advertiser = adapter.getBluetoothLeAdvertiser();
            if (advertiser == null) { update("BLE advertising unavailable", "NO_ADVERTISER"); return; }
            callback = newCallback();
            server = manager.openGattServer(context, callback);
            if (server == null) { closeSession(); update("Cannot open BLE server", "GATT_SERVER_REJECTED"); return; }
            buildServices();
            update("Registering BLE HID…", "GATT_OPEN");
            timer.postDelayed(setupExpiry, 8000L);
            addNext();
        } catch (RuntimeException error) {
            closeSession();
            update("BLE unavailable · Retry BLE", "OPEN_ERROR " + error.getClass().getSimpleName());
        }
    }

    private BluetoothGattCharacteristic characteristic(UUID id, int properties, int permissions) {
        return new BluetoothGattCharacteristic(id, properties, permissions);
    }
    private void add(BluetoothGattService service, BluetoothGattCharacteristic c) {
        if (!service.addCharacteristic(c)) throw new IllegalStateException("Characteristic rejected");
    }
    private void buildServices() {
        serviceQueue.clear();
        BluetoothGattService hid = new BluetoothGattService(BleHidProtocol.HID_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);
        add(hid, characteristic(BleHidProtocol.HID_INFO, BluetoothGattCharacteristic.PROPERTY_READ, READ));
        add(hid, characteristic(BleHidProtocol.REPORT_MAP, BluetoothGattCharacteristic.PROPERTY_READ, READ));
        add(hid, characteristic(BleHidProtocol.CONTROL_POINT, BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE, WRITE));
        input = characteristic(BleHidProtocol.REPORT,
                BluetoothGattCharacteristic.PROPERTY_READ | BluetoothGattCharacteristic.PROPERTY_NOTIFY, READ);
        if (!input.addDescriptor(new BluetoothGattDescriptor(BleHidProtocol.CCC,
                BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED | BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED))
                || !input.addDescriptor(new BluetoothGattDescriptor(BleHidProtocol.REPORT_REFERENCE,
                BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED)))
            throw new IllegalStateException("Descriptor rejected");
        add(hid, input);
        BluetoothGattService bas = new BluetoothGattService(BleHidProtocol.BATTERY_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);
        add(bas, characteristic(BleHidProtocol.BATTERY_LEVEL, BluetoothGattCharacteristic.PROPERTY_READ, READ));
        BluetoothGattService dis = new BluetoothGattService(BleHidProtocol.DEVICE_INFO_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);
        add(dis, characteristic(BleHidProtocol.PNP_ID, BluetoothGattCharacteristic.PROPERTY_READ, READ));
        // Add sequentially; Android requires waiting for each service-added callback.
        serviceQueue.add(dis);
        serviceQueue.add(bas);
        serviceQueue.add(hid);
    }

    private void addNext() {
        if (serviceQueue.isEmpty()) {
            adding = null;
            ready = true;
            timer.removeCallbacks(setupExpiry);
            update("BLE HID service ready", "SERVICES_READY");
            if (foreground) advertise();
            return;
        }
        BluetoothGattService next = serviceQueue.removeFirst();
        adding = next.getUuid();
        if (!server.addService(next)) {
            closeSession();
            update("BLE service rejected · Retry BLE", "ADD_SERVICE_REJECTED");
        }
    }
    private synchronized void expireSetup() {
        if (server != null && !ready) {
            closeSession();
            update("BLE setup timed out · Retry BLE", "SERVICE_TIMEOUT");
        }
    }

    /** Explicit, bounded connectable advertising. Include HID UUID in primary packets. */
    public synchronized void advertise() {
        if (disposed || !foreground) return;
        if (!ready || server == null) { status.accept("Wait for BLE service or Retry BLE"); return; }
        if (host != null) { status.accept("Disconnect host before advertising"); return; }
        stopAds();
        AdvertiseCallback next = new AdvertiseCallback() {
            @Override public void onStartSuccess(AdvertiseSettings settings) {
                synchronized (BleHidBackend.this) {
                    if (advertising != this) return;
                    update("BLE visible · pair from TV", "ADV_STARTED HID_UUID=1812 GAMEPAD");
                    timer.removeCallbacks(advertiseExpiry);
                    timer.postDelayed(advertiseExpiry, ADVERTISE_MS);
                }
            }
            @Override public void onStartFailure(int errorCode) {
                synchronized (BleHidBackend.this) {
                    if (advertising != this) return;
                    advertising = null;
                    timer.removeCallbacks(advertiseExpiry);
                    update("BLE advertise failed · " + errorCode, "ADV_FAILED CODE=" + errorCode);
                }
            }
        };
        advertising = next;
        timer.postDelayed(advertiseExpiry, ADVERTISE_MS);
        try {
            AdvertiseSettings settings = new AdvertiseSettings.Builder()
                    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                    .setConnectable(true).setTimeout((int) ADVERTISE_MS).build();
            // The public API permits the existing adapter name, not a custom GAP appearance.
            // Use the primary packet when it fits, otherwise use the scan response.
            String name = adapter.getName();
            int nameBytes = name == null ? 0 : name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            boolean primaryName = nameBytes > 0 && nameBytes <= 22;
            AdvertiseData data = new AdvertiseData.Builder()
                    .addServiceUuid(new ParcelUuid(BleHidProtocol.HID_SERVICE))
                    .setIncludeDeviceName(primaryName).build();
            AdvertiseData scan = new AdvertiseData.Builder()
                    .setIncludeDeviceName(!primaryName && nameBytes > 0 && nameBytes <= 29)
                    .build();
            advertiser.startAdvertising(settings, data, scan, next);
            update("Starting BLE advertising…", "ADV_REQUEST HID_UUID=1812");
        } catch (RuntimeException error) {
            stopAds();
            update("BLE advertising unavailable", "ADV_ERROR " + error.getClass().getSimpleName());
        }
    }
    private synchronized void expireAdvertisement() {
        if (advertising != null) { stopAds(); update("BLE visibility expired", "ADV_EXPIRED"); }
    }
    private void stopAds() {
        timer.removeCallbacks(advertiseExpiry);
        AdvertiseCallback old = advertising;
        advertising = null;
        if (old != null && advertiser != null) {
            try { advertiser.stopAdvertising(old); } catch (RuntimeException ignored) {}
            Diagnostics.event("BLE_HID", "ADV_STOP", -1);
        }
    }

    private boolean isHost(BluetoothDevice d) { return host != null && host.equals(d); }
    private boolean bonded() {
        try { return host != null && host.getBondState() == BluetoothDevice.BOND_BONDED; }
        catch (RuntimeException ignored) { return false; }
    }
    private boolean authorized() { return host != null && host.equals(approved) && bonded(); }
    public synchronized BluetoothDevice candidate() { return bonded() ? host : null; }
    public synchronized String checkState() {
        if (host != null) {
            if (!bonded()) return "BLE linked · complete system pairing";
            if (!subscribed) return "BLE bonded · waiting for HID subscription";
            if (!authorized()) return "BLE ready · approve host";
            if (suspended) return "BLE host suspended";
            return "BLE HID connected";
        }
        if (advertising != null) return "BLE visible · pair from TV";
        return ready ? "BLE ready · Make visible" : "BLE unavailable · Retry BLE";
    }
    public synchronized void approve(BluetoothDevice candidate) throws IOException {
        if (!foreground || !isHost(candidate) || !bonded()) throw new IOException("No bonded BLE host to approve.");
        approved = candidate;
        update(checkState(), "HOST_APPROVED SUBSCRIBED=" + subscribed);
    }

    private void clearPeer() {
        host = null; approved = null; subscribed = false; suspended = false;
        waitingNotification = false; notificationResult = -1; mtu = 23;
        lastInput = BleHidProtocol.neutral();
        notifyAll();
    }
    public synchronized void disconnect() {
        BluetoothDevice target = host;
        if (target == null) return;
        Diagnostics.event("BLE_HID", "USER_DISCONNECT CONNECTED_MS=" + elapsed(), -1);
        clearPeer();
        if (server != null) {
            try { server.cancelConnection(target); } catch (RuntimeException ignored) {}
        }
        status.accept("BLE host disconnected · Make visible");
    }
    private long elapsed() { return connectedAt < 0 ? -1 : Diagnostics.now() - connectedAt; }

    /** System pairing can briefly obscure the Activity; no commands or new visible peers then. */
    public synchronized void suspend() {
        foreground = false;
        stopAds();
        timer.removeCallbacks(backgroundExpiry);
        timer.postDelayed(backgroundExpiry, BACKGROUND_GRACE_MS);
    }
    private synchronized void expireBackground() {
        if (!foreground) closeSession();
    }
    public synchronized void close() {
        disposed = true; foreground = false;
        closeSession();
    }
    private void closeSession() {
        stopAds();
        timer.removeCallbacks(setupExpiry);
        timer.removeCallbacks(backgroundExpiry);
        BluetoothGattServer old = server;
        BluetoothDevice oldHost = authorized() ? host : null;
        server = null; callback = null; ready = false; adding = null; input = null;
        serviceQueue.clear();
        clearPeer();
        if (old != null) {
            if (oldHost != null) try { old.cancelConnection(oldHost); } catch (RuntimeException ignored) {}
            try { old.close(); } catch (RuntimeException ignored) {}
            Diagnostics.event("BLE_HID", "GATT_CLOSED", -1);
        }
    }

    // Callback operations are serialized with the short-lived foreground session.
    private BluetoothGattServerCallback newCallback() {
        return new BluetoothGattServerCallback() {
            @Override public void onServiceAdded(int result, BluetoothGattService added) {
                synchronized (BleHidBackend.this) {
                    if (callback != this || server == null || !added.getUuid().equals(adding)) return;
                    Diagnostics.event("BLE_GATT", "SERVICE_ADDED UUID=" + added.getUuid() + " STATUS=" + result, -1);
                    if (result != BluetoothGatt.GATT_SUCCESS) {
                        closeSession(); update("BLE service registration failed", "SERVICE_FAILED CODE=" + result);
                        return;
                    }
                    try { addNext(); }
                    catch (RuntimeException error) { closeSession(); update("BLE setup unavailable", "SERVICE_ERROR"); }
                }
            }
            @Override public void onConnectionStateChange(BluetoothDevice d, int result, int state) {
                synchronized (BleHidBackend.this) {
                    if (callback != this || server == null) return;
                    Diagnostics.event("BLE_GATT", "STATE=" + state + " STATUS=" + result + " MATCH=" + isHost(d), -1);
                    if (state == BluetoothProfile.STATE_CONNECTED && result == BluetoothGatt.GATT_SUCCESS) {
                        if (isHost(d)) return;
                        if (!ready || !foreground || advertising == null || host != null) {
                            // Do not tear down unrelated system BLE links (e.g. the companion phone).
                            // This server will refuse characteristic/descriptor access for other peers.
                            Diagnostics.event("BLE_GATT", "UNEXPECTED_PEER_IGNORED", -1);
                            return;
                        }
                        host = d; approved = null; subscribed = false; suspended = false;
                        mtu = 23; lastInput = BleHidProtocol.neutral(); connectedAt = Diagnostics.now();
                        stopAds();
                        update(checkState(), "LINK_CONNECTED BONDED=" + bonded());
                    } else if (isHost(d) && (state == BluetoothProfile.STATE_DISCONNECTED || result != BluetoothGatt.GATT_SUCCESS)) {
                        update("BLE disconnected · Make visible", "LINK_DISCONNECTED STATUS=" + result + " CONNECTED_MS=" + elapsed());
                        clearPeer();
                    }
                }
            }
            @Override public void onMtuChanged(BluetoothDevice d, int value) {
                synchronized (BleHidBackend.this) {
                    if (callback == this && isHost(d)) { mtu = Math.max(23, value); Diagnostics.event("BLE_GATT", "MTU=" + value, -1); }
                }
            }
            @Override public void onCharacteristicReadRequest(BluetoothDevice d, int request, int offset, BluetoothGattCharacteristic c) {
                synchronized (BleHidBackend.this) {
                    if (callback != this || server == null) return;
                    UUID u = c.getUuid();
                    byte[] data = null;
                    if (isHost(d)) {
                        if (u.equals(BleHidProtocol.HID_INFO)) data = BleHidProtocol.hidInfo();
                        else if (u.equals(BleHidProtocol.REPORT_MAP)) data = BleHidProtocol.reportMap();
                        else if (u.equals(BleHidProtocol.REPORT)) data = lastInput.clone();
                        else if (u.equals(BleHidProtocol.PNP_ID)) data = BleHidProtocol.pnpId();
                        else if (u.equals(BleHidProtocol.BATTERY_LEVEL)) {
                            BatteryManager bm = context.getSystemService(BatteryManager.class);
                            int battery = bm == null ? -1 : bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                            if (battery >= 0 && battery <= 100) data = new byte[]{(byte) battery};
                        }
                    }
                    read(d, request, offset, data, u);
                }
            }
            @Override public void onDescriptorReadRequest(BluetoothDevice d, int request, int offset, BluetoothGattDescriptor desc) {
                synchronized (BleHidBackend.this) {
                    if (callback != this || server == null) return;
                    UUID u = desc.getUuid();
                    byte[] data = isHost(d) && u.equals(BleHidProtocol.CCC) ? BleHidProtocol.ccc(subscribed)
                            : isHost(d) && u.equals(BleHidProtocol.REPORT_REFERENCE) ? BleHidProtocol.reportReference() : null;
                    read(d, request, offset, data, u);
                }
            }
            @Override public void onDescriptorWriteRequest(BluetoothDevice d, int request, BluetoothGattDescriptor desc,
                    boolean prepared, boolean response, int offset, byte[] value) {
                synchronized (BleHidBackend.this) {
                    if (callback != this || server == null) return;
                    int result = REQUEST_NOT_SUPPORTED;
                    if (isHost(d) && desc.getUuid().equals(BleHidProtocol.CCC) && !prepared && offset == 0) {
                        if (BleHidProtocol.validCcc(value)) {
                            subscribed = value[0] == 1; result = BluetoothGatt.GATT_SUCCESS;
                            update(checkState(), "CCC ENABLED=" + subscribed + " BONDED=" + bonded());
                        } else result = INVALID_LENGTH;
                    }
                    if (response) respond(d, request, result, offset, null);
                }
            }
            @Override public void onCharacteristicWriteRequest(BluetoothDevice d, int request, BluetoothGattCharacteristic c,
                    boolean prepared, boolean response, int offset, byte[] value) {
                synchronized (BleHidBackend.this) {
                    if (callback != this || server == null) return;
                    int result = REQUEST_NOT_SUPPORTED;
                    if (isHost(d) && c.getUuid().equals(BleHidProtocol.CONTROL_POINT) && !prepared && offset == 0) {
                        if (BleHidProtocol.validControl(value)) {
                            suspended = value[0] == 0; result = BluetoothGatt.GATT_SUCCESS;
                            update(checkState(), "CONTROL SUSPENDED=" + suspended);
                        } else result = INVALID_LENGTH;
                    }
                    if (response) respond(d, request, result, offset, null);
                }
            }
            @Override public void onExecuteWrite(BluetoothDevice d, int request, boolean execute) {
                synchronized (BleHidBackend.this) {
                    if (callback == this && server != null) respond(d, request, REQUEST_NOT_SUPPORTED, 0, null);
                }
            }
            @Override public void onNotificationSent(BluetoothDevice d, int result) {
                synchronized (BleHidBackend.this) {
                    if (callback != this || !isHost(d) || !waitingNotification) return;
                    notificationResult = result; waitingNotification = false; BleHidBackend.this.notifyAll();
                }
            }
        };
    }

    private void read(BluetoothDevice d, int request, int offset, byte[] data, UUID u) {
        byte[] chunk = BleHidProtocol.readChunk(data, offset, mtu);
        int result = data == null ? REQUEST_NOT_SUPPORTED : chunk == null
                ? BluetoothGatt.GATT_INVALID_OFFSET : BluetoothGatt.GATT_SUCCESS;
        Diagnostics.event("BLE_GATT", "READ UUID=" + u + " OFFSET=" + offset + " SIZE=" + (chunk == null ? 0 : chunk.length)
                + " STATUS=" + result, -1);
        respond(d, request, result, offset, chunk);
    }
    private void respond(BluetoothDevice d, int request, int result, int offset, byte[] data) {
        try { if (!server.sendResponse(d, request, result, offset, data)) Diagnostics.event("BLE_GATT", "RESPONSE_REJECTED", -1); }
        catch (RuntimeException ignored) { Diagnostics.event("BLE_GATT", "RESPONSE_ERROR", -1); }
    }

    @Override public String name() { return "Bluetooth LE HID"; }
    @Override public Set<RemoteKey> capabilities() { return HidReports.Mode.GAMEPAD.capabilities(); }
    @Override public synchronized void ping() throws IOException {
        if (!foreground || server == null || !authorized() || !subscribed || suspended) {
            Diagnostics.event("BLE_HID", "KEY_BLOCKED FOREGROUND=" + foreground + " BONDED=" + bonded()
                    + " APPROVED=" + authorized() + " SUBSCRIBED=" + subscribed + " SUSPENDED=" + suspended, -1);
            throw new IOException("BLE host not ready · approve bonded host.");
        }
    }

    /** Called only by the remote worker; one in-flight notification, bounded wait. */
    @SuppressWarnings("deprecation")
    private synchronized void notifyInput(BluetoothDevice d, byte[] value, boolean release) throws IOException {
        if (server == null || !isHost(d) || !authorized() || !subscribed || waitingNotification
                || (!release && (!foreground || suspended))) {
            if (release && isHost(d)) disconnect();
            throw new IOException("BLE link no longer ready.");
        }
        waitingNotification = true; notificationResult = -1; lastInput = value.clone();
        long started = Diagnostics.now();
        try {
            boolean accepted;
            if (Build.VERSION.SDK_INT >= 33)
                accepted = server.notifyCharacteristicChanged(d, input, false, value) == BluetoothStatusCodes.SUCCESS;
            else { input.setValue(value); accepted = server.notifyCharacteristicChanged(d, input, false); }
            if (!accepted) throw new IOException("BLE notification rejected.");
            long deadline = Diagnostics.now() + NOTIFY_WAIT_MS;
            while (waitingNotification && isHost(d) && server != null) {
                long left = deadline - Diagnostics.now();
                if (left <= 0) break;
                try { wait(left); }
                catch (InterruptedException error) {
                    Thread.currentThread().interrupt(); throw new IOException("BLE notification interrupted.");
                }
            }
            if (waitingNotification || notificationResult != BluetoothGatt.GATT_SUCCESS)
                throw new IOException("BLE notification incomplete.");
            Diagnostics.event("BLE_REPORT", release ? "RELEASE_OK" : "PRESS_OK", Diagnostics.now() - started);
        } catch (RuntimeException error) {
            Diagnostics.event("BLE_REPORT", release ? "RELEASE_ERROR" : "PRESS_ERROR", Diagnostics.now() - started);
            disconnect(); throw new IOException("BLE notification failed.", error);
        } catch (IOException error) {
            Diagnostics.event("BLE_REPORT", (release ? "RELEASE_FAILED" : "PRESS_FAILED") + " STATUS=" + notificationResult,
                    Diagnostics.now() - started);
            disconnect(); throw error; // uncertain delivery: terminate link rather than leave a key held
        } finally { waitingNotification = false; }
    }

    @Override public void press(RemoteKey key) throws Exception {
        BluetoothDevice target;
        synchronized (this) { ping(); target = host; }
        HidReports.Report report = HidReports.forKey(HidReports.Mode.GAMEPAD, true, key);
        notifyInput(target, report.press, false);
        try { Thread.sleep(30); }
        finally { notifyInput(target, report.release(), true); }
    }
}
