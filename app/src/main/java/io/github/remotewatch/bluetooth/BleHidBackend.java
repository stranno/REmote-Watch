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
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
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
import java.util.HashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * A BLE HID peripheral (HOGP), independent of Classic HID; one active host at a time.
 * No global Bluetooth adapter name/class changes and no automatic bonding.
 * Android enforces encrypted attribute access. A bonded host must also be explicitly
 * approved on the watch before any input reports are sent.
 */
public final class BleHidBackend implements RemoteBackend {
    private static final long ADVERTISE_MS = 120_000L,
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
    private BluetoothDevice host, approved, expected, reconnectPending, pairingTv;
    private final Set<BluetoothDevice> connectedPeers = new HashSet<>();
    private final Set<BluetoothDevice> encryptedPeers = new HashSet<>();
    private final SharedPreferences trust;
    private boolean listening;
    private final Runnable reconnectExpiry = this::expireReconnect;
    private static final long AUTO_CONNECT_GRACE_MS = 15_000L, DIRECT_RETRY_DELAY_MS = 1500L;
    private boolean directTried;
    private BluetoothDevice directRetryTarget;
    private final Runnable directFallback = this::beginDirectFallback;
    private final Runnable directRetry = this::runDirectRetry;
    private static final long REFRESH_FALLBACK_MS = 2200L, REFRESH_AFTER_DISCONNECT_MS = 500L;
    private long backgroundDeadline;
    private BluetoothDevice refreshTarget;
    private final Runnable refreshResume = this::resumeRefresh;
    private boolean foreground, disposed, ready, subscribed, subscriptionKnown, suspended, waitingNotification;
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
        trust = this.context.getSharedPreferences("ble_hid_trust_v1", Context.MODE_PRIVATE);
        migrateLegacyTrust();
    }

    private void update(String message, String event) {
        Diagnostics.event("BLE_HID", event, -1);
        status.accept(message);
    }

    /** Explicit entry or resume, never a service or process-wide advertising mode. */
    public synchronized void open() {
        if (disposed) return;
        if (!foreground) directTried = false;
        // Handler delays use uptime, which excludes deep sleep on a watch.
        if (backgroundDeadline != 0) {
            if (Diagnostics.now() >= backgroundDeadline) expireBackground();
            else {
                backgroundDeadline = 0;
                Diagnostics.event("BLE_HID", "BACKGROUND_RESUME LINK=" + (host != null)
                        + " ENCRYPTED_SEEN=" + encryptedPeers.contains(host), -1);
            }
        }
        foreground = true;
        Diagnostics.event("BLE_HID", "FOREGROUND", -1);
        timer.removeCallbacks(backgroundExpiry);
        if (server != null) {
            if (ready && host == null && advertising == null) waitForHost();
            else status.accept(checkState());
            return;
        }
        try {
            if (manager == null || adapter == null || !adapter.isEnabled()) {
                update("Enable Bluetooth first", "ADAPTER_OFF"); return;
            }
            advertiser = adapter.getBluetoothLeAdvertiser();
            if (advertiser == null) { update("BLE advertising unavailable", "NO_ADVERTISER"); return; }
            expected = rememberedHost();
            listenForSecurity();
            Diagnostics.event("BLE_HID", "REMEMBERED_HOST=" + (expected != null)
                    + " TARGET=" + peerId(expected), -1);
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
            if (expected != null && connectedPeers.contains(expected)) attach(expected, "EXISTING_LINK");
            if (foreground && host == null) waitForHost();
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
        // Keep the same advertising window alive across repeat requests; don't
        // change its identity or interrupt a slow TV's discovery.
        if (advertising != null) { status.accept(checkState()); return; }
        AdvertiseCallback next = new AdvertiseCallback() {
            @Override public void onStartSuccess(AdvertiseSettings settings) {
                synchronized (BleHidBackend.this) {
                    if (advertising != this) return;
                    update(expected == null ? "BLE visible · pair from TV" : "BLE visible · waiting for paired host",
                            "ADV_STARTED HID_UUID=1812 GAMEPAD TARGET=" + peerId(expected));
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
            // Faster/high-power discovery is bounded to the existing pairing/
            // reconnect window and stops as soon as the selected HID host attaches.
            AdvertiseSettings.Builder settingsBuilder = new AdvertiseSettings.Builder()
                    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                    .setConnectable(true).setTimeout((int) ADVERTISE_MS);
            if (Build.VERSION.SDK_INT >= 34) settingsBuilder.setDiscoverable(true);
            AdvertiseSettings settings = settingsBuilder.build();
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
            update("Starting BLE advertising…", "ADV_REQUEST HID_UUID=1812 MODE=FAST TARGET=" + peerId(expected));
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

    /** Local diagnostic suffix only; never use it to identify or authorize a peer. */
    private static String peerId(BluetoothDevice d) {
        if (d == null) return "none";
        String address = d.getAddress();
        return address == null || address.length() < 5 ? "?" : address.substring(address.length() - 5);
    }

    private boolean isBonded(BluetoothDevice d) {
        try { return d != null && d.getBondState() == BluetoothDevice.BOND_BONDED; }
        catch (RuntimeException ignored) { return false; }
    }

    private static final String APPROVED_PREFIX = "approved.", CCC_PREFIX = "ccc.", LAST_HOST = "last_address";
    private static String approvalKey(String address) { return APPROVED_PREFIX + address; }
    private static String cccKey(String address) { return CCC_PREFIX + address; }

    /** Migrate the single host from 0.1.1.8/9 without erasing any system bond. */
    private void migrateLegacyTrust() {
        String old = trust.getString("address", "");
        if (old.isEmpty()) return;
        SharedPreferences.Editor edit = trust.edit().remove("address").remove("ccc");
        if (BluetoothAdapter.checkBluetoothAddress(old) && !trust.contains(approvalKey(old))) {
            edit.putBoolean(approvalKey(old), true).putString(LAST_HOST, old);
            // Old false also meant "CCC not seen". Do not invent a known disabled value.
            if (trust.getBoolean("ccc", false)) edit.putBoolean(cccKey(old), true);
            Diagnostics.event("BLE_HID", "HOST_REGISTRY_MIGRATED", -1);
        }
        edit.apply();
    }

    private boolean remembered(BluetoothDevice d) {
        return d != null && isBonded(d) && trust.getBoolean(approvalKey(d.getAddress()), false);
    }

    public synchronized boolean isRemembered(BluetoothDevice d) { return remembered(d); }

    private void revoke(String address) {
        SharedPreferences.Editor edit = trust.edit().remove(approvalKey(address)).remove(cccKey(address));
        if (address.equals(trust.getString(LAST_HOST, ""))) edit.remove(LAST_HOST);
        edit.apply();
    }

    private void saveSubscription(BluetoothDevice d) {
        if (!isHost(d) || !subscriptionKnown || !isBonded(d)) return;
        trust.edit().putBoolean(cccKey(d.getAddress()), subscribed).apply();
        Diagnostics.event("BLE_HID", "CCC_SAVED ENABLED=" + subscribed + " PEER=" + peerId(d), -1);
    }

    private void saveCurrentHost(BluetoothDevice d) {
        String address = d.getAddress();
        SharedPreferences.Editor edit = trust.edit().putBoolean(approvalKey(address), true)
                .putString(LAST_HOST, address);
        if (subscriptionKnown) edit.putBoolean(cccKey(address), subscribed);
        else edit.remove(cccKey(address));
        edit.apply();
    }

    private BluetoothDevice rememberedHost() {
        try {
            Set<BluetoothDevice> bonds = adapter.getBondedDevices();
            Set<String> addresses = new HashSet<>();
            List<BluetoothDevice> approvedBonds = new ArrayList<>();
            for (BluetoothDevice d : bonds) {
                if (!isBonded(d)) continue;
                addresses.add(d.getAddress());
                if (remembered(d)) approvedBonds.add(d);
            }
            // Scope invalidation to the removed peer; other TVs stay remembered.
            for (String key : trust.getAll().keySet()) {
                String address;
                if (key.startsWith(APPROVED_PREFIX)) address = key.substring(APPROVED_PREFIX.length());
                else if (key.startsWith(CCC_PREFIX)) address = key.substring(CCC_PREFIX.length());
                else continue;
                if (!addresses.contains(address) && BluetoothAdapter.checkBluetoothAddress(address)
                        && adapter.getRemoteDevice(address).getBondState() == BluetoothDevice.BOND_NONE) {
                    revoke(address);
                    Diagnostics.event("BLE_HID", "REMEMBERED_BOND_MISSING", -1);
                }
            }
            String last = trust.getString(LAST_HOST, "");
            for (BluetoothDevice d : approvedBonds)
                if (last.equals(d.getAddress())) return d;
            if (approvedBonds.size() == 1) return approvedBonds.get(0);
        } catch (RuntimeException error) {
            Diagnostics.event("BLE_HID", "REMEMBERED_LOOKUP_FAILED", -1);
        }
        return null;
    }

    public synchronized List<BluetoothDevice> pairedHosts() {
        List<BluetoothDevice> devices = new ArrayList<>(adapter.getBondedDevices());
        // Known working hosts first; retain all OS bonds as device type can be uncertain.
        devices.sort((a, b) -> {
            int order = Boolean.compare(remembered(b), remembered(a));
            if (order != 0) return order;
            String na = a.getName(), nb = b.getName();
            return (na == null ? "" : na).compareToIgnoreCase(nb == null ? "" : nb);
        });
        return devices;
    }

    /** Explicit selection, never infer identity from a device name or random address. */
    public synchronized void reconnect(BluetoothDevice d) throws IOException {
        if (!foreground || !isBonded(d) || server == null) throw new IOException("Paired host unavailable.");
        if (d.equals(expected) && host == null && (reconnectPending != null
                || directRetryTarget != null || advertising != null)) {
            Diagnostics.event("BLE_HID", "RECONNECT_SAME_TARGET TARGET=" + peerId(d), -1);
            waitForHost();
            return;
        }
        cancelRefresh();
        cancelPendingReconnect();
        stopAds();
        if (!d.equals(expected)) directTried = false;
        pairingTv = null;
        expected = d;
        if (host != null && !isHost(d)) {
            BluetoothDevice old = host;
            boolean wasApproved = authorized();
            clearPeer();
            if (wasApproved) {
                try { server.cancelConnection(old); }
                catch (RuntimeException error) {
                    Diagnostics.event("BLE_HID", "HOST_SWITCH_CANCEL_ERROR", -1);
                }
            }
            Diagnostics.event("BLE_HID", "HOST_SWITCH OLD_APPROVED=" + wasApproved, -1);
        }
        Diagnostics.event("BLE_HID", "USER_RECONNECT REMEMBERED=" + remembered(d)
                + " TARGET=" + peerId(d) + " TYPE=" + d.getType(), -1);
        if (host != null) {
            if (needsSecurityRefresh()) beginRefresh("USER_SELECTED");
            else status.accept(checkState());
            return;
        }
        if (ready && connectedPeers.contains(d)) attach(d, "EXISTING_LINK");
        if (ready && host == null) waitForHost();
        else status.accept(checkState());
    }

    public synchronized void reconnectRemembered() {
        if (refreshTarget != null) { status.accept(checkState()); return; }
        if (host != null) {
            if (needsSecurityRefresh()) beginRefresh("USER");
            else status.accept(checkState());
            return;
        }
        if (expected == null) expected = rememberedHost();
        if (reconnectPending == null && directRetryTarget == null && advertising == null) directTried = false;
        waitForHost();
    }

    /** Explicit reverse pairing. Discovery alone must never replace a working link. */
    public synchronized void pairScannedTv(BluetoothDevice d) throws IOException {
        if (!foreground || !ready || server == null || advertising == null || !listening)
            throw new IOException("Use Pair another BLE host first");
        if (host != null || expected != null || refreshTarget != null)
            throw new IOException("Disconnect host, then Pair another BLE host");
        try {
            if (d.getBondState() != BluetoothDevice.BOND_NONE)
                throw new IOException("Already paired or pairing");
            // API 36 has no public createBond(transport). A dual-mode peer may pick Classic.
            int type = d.getType();
            if (!d.createBond()) throw new IOException("Android declined pairing");
            pairingTv = d;
            expected = d;
            update("Confirm pairing on both devices", "TV_PAIR_REQUEST TYPE=" + type + " PEER=" + peerId(d));
        } catch (RuntimeException error) {
            throw new IOException("Bluetooth pairing unavailable", error);
        }
    }

    public synchronized void pairAnother() {
        if (host != null) { status.accept("Disconnect current host first"); return; }
        cancelRefresh();
        cancelPendingReconnect();
        pairingTv = null;
        expected = null;
        directTried = false;
        advertise();
    }

    public synchronized void forgetApproval() {
        cancelRefresh();
        BluetoothDevice target = host != null ? host : expected != null ? expected : rememberedHost();
        if (target == null) { status.accept("No selected BLE host"); return; }
        revoke(target.getAddress());
        if (isHost(target)) approved = null;
        Diagnostics.event("BLE_HID", "SELECTED_APPROVAL_FORGOTTEN", -1);
        status.accept(checkState());
    }

    private void waitForHost() {
        if (!foreground || !ready || host != null || server == null || refreshTarget != null) return;
        if (expected != null && connectedPeers.contains(expected)) {
            attach(expected, "EXISTING_LINK");
            return;
        }
        advertise(); // central may initiate the connection independently of our request
        if (expected == null || !isBonded(expected) || reconnectPending != null
                || directRetryTarget != null) return;
        requestConnection(expected, true);
    }

    private void requestConnection(BluetoothDevice target, boolean auto) {
        try {
            reconnectPending = target;
            boolean requested = server.connect(target, auto);
            Diagnostics.event("BLE_HID", "RECONNECT_REQUEST ACCEPTED=" + requested
                    + " AUTO=" + auto + " TARGET=" + peerId(target), -1);
            if (requested) timer.postDelayed(reconnectExpiry, ADVERTISE_MS);
            else reconnectPending = null;
            if (auto && !directTried) {
                timer.removeCallbacks(directFallback);
                timer.postDelayed(directFallback, requested ? AUTO_CONNECT_GRACE_MS : DIRECT_RETRY_DELAY_MS);
            }
        } catch (RuntimeException error) {
            reconnectPending = null;
            Diagnostics.event("BLE_HID", "RECONNECT_ERROR " + error.getClass().getSimpleName(), -1);
        }
    }

    private synchronized void beginDirectFallback() {
        if (directTried || !foreground || !ready || server == null || host != null
                || expected == null || !isBonded(expected) || advertising == null
                || refreshTarget != null) return;
        BluetoothDevice target = expected;
        directTried = true;
        cancelPendingReconnect(); // keep advertising; replace only our outgoing request
        directRetryTarget = target;
        Diagnostics.event("BLE_HID", "DIRECT_FALLBACK_SCHEDULE TARGET=" + peerId(target), -1);
        timer.postDelayed(directRetry, DIRECT_RETRY_DELAY_MS);
    }

    private synchronized void runDirectRetry() {
        BluetoothDevice target = directRetryTarget;
        directRetryTarget = null;
        if (target == null || !foreground || !ready || server == null || host != null
                || !target.equals(expected) || !isBonded(target) || advertising == null) return;
        requestConnection(target, false);
    }

    private synchronized void expireReconnect() {
        if (reconnectPending != null) {
            cancelPendingReconnect();
            update(checkState(), "RECONNECT_TIMEOUT");
        }
    }

    private void clearReconnectTimers() {
        timer.removeCallbacks(reconnectExpiry);
        timer.removeCallbacks(directFallback);
        timer.removeCallbacks(directRetry);
        directRetryTarget = null;
    }
    private void cancelPendingReconnect() {
        clearReconnectTimers();
        BluetoothDevice target = reconnectPending;
        reconnectPending = null;
        if (target != null && server != null && !isHost(target)) {
            try { server.cancelConnection(target); } catch (RuntimeException ignored) {}
        }
    }

    private boolean needsSecurityRefresh() {
        return foreground && ready && server != null && host != null && authorized()
                && remembered(host) && subscribed && !encryptedPeers.contains(host)
                && !waitingNotification;
    }

    // A cached link may predate our encryption listener. Missing evidence blocks
    // input, but only an explicit user request should tear down that link.
    private void beginRefresh(String source) {
        if (!needsSecurityRefresh() || refreshTarget != null) return;
        BluetoothDevice target = host;
        cancelPendingReconnect();
        stopAds();
        expected = target;
        clearPeer(); // invalidate only this app's session flags, not system bonding or stored CCC
        refreshTarget = target;
        try {
            server.cancelConnection(target);
            update("Refreshing saved Bluetooth link…", "SECURITY_REFRESH_BEGIN SOURCE=" + source);
            // Prefer a real disconnect callback; if Android does not deliver it,
            // still perform one bounded retry after a grace period.
            timer.postDelayed(refreshResume, REFRESH_FALLBACK_MS);
        } catch (RuntimeException error) {
            refreshTarget = null;
            update("Reconnect BLE to retry", "SECURITY_REFRESH_ERROR " + error.getClass().getSimpleName());
        }
    }

    private synchronized void resumeRefresh() {
        BluetoothDevice target = refreshTarget;
        refreshTarget = null;
        timer.removeCallbacks(refreshResume);
        if (target == null || !foreground || !ready || server == null
                || !target.equals(expected) || !remembered(target) || host != null) return;
        update("Reconnecting saved Bluetooth host…", "SECURITY_REFRESH_RECONNECT");
        waitForHost();
    }

    private void cancelRefresh() {
        timer.removeCallbacks(refreshResume);
        refreshTarget = null;
    }

    private void attach(BluetoothDevice d, String source) {
        if (host != null || !ready) return;
        cancelRefresh();
        host = d;
        boolean trusted = remembered(d);
        approved = trusted ? d : null;
        // A TV may subscribe and reconnect before the user can approve it.
        // Restore only the descriptor value. Approval is still checked separately.
        subscriptionKnown = isBonded(d) && trust.contains(cccKey(d.getAddress()));
        subscribed = subscriptionKnown && trust.getBoolean(cccKey(d.getAddress()), false);
        if (trusted) trust.edit().putString(LAST_HOST, d.getAddress()).apply();
        suspended = false; mtu = 23; lastInput = BleHidProtocol.neutral(); connectedAt = Diagnostics.now();
        if (d.equals(reconnectPending)) reconnectPending = null;
        clearReconnectTimers();
        stopAds();
        update(checkState(), "LINK_CONNECTED SOURCE=" + source + " BONDED=" + bonded()
                + " REMEMBERED=" + trusted + " CCC_RESTORED=" + subscribed
                + " ENCRYPTED_SEEN=" + encryptedPeers.contains(d) + " PEER=" + peerId(d));
    }

    // All HID attributes exposed here have encrypted read/write permissions.
    // On API 36 also observe link-encryption changes, including cached HID clients
    // that do not repeat a CCC write. Never treat a bond alone as proof of encryption.
    private void noteSecureTraffic(BluetoothDevice d) {
        // A selected, bonded device can already share a system ACL when the
        // app opens its GATT server. Its encrypted request proves this link
        // reaches our server even if Android did not repeat the state callback.
        if (host == null && ready && d.equals(expected) && isBonded(d))
            attach(d, "EXPECTED_GATT_REQUEST");
        if (isHost(d) && encryptedPeers.add(d)) {
            update(checkState(), "ENCRYPTED_GATT_TRAFFIC");
        }
    }
    private final BroadcastReceiver securityReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            synchronized (BleHidBackend.this) {
                if (!listening || server == null) return;
                BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (d == null) return;
                if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(i.getAction())
                        && i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1) == BluetoothDevice.BOND_NONE) {
                    if (trust.contains(approvalKey(d.getAddress())) || trust.contains(cccKey(d.getAddress()))) {
                        revoke(d.getAddress());
                        Diagnostics.event("BLE_HID", "BOND_REMOVED_TRUST_CLEARED", -1);
                    }
                    if (isHost(d)) { approved = null; subscribed = false; subscriptionKnown = false; }
                    encryptedPeers.remove(d);
                    if (d.equals(pairingTv) && !isBonded(d)) {
                        pairingTv = null;
                        if (d.equals(expected)) expected = null;
                        update("Pairing cancelled · retry pairing", "TV_BOND_NONE");
                    }
                } else if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(i.getAction())
                        && i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1) == BluetoothDevice.BOND_BONDED
                        && (isHost(d) || d.equals(pairingTv)) && isBonded(d)) {
                    if (d.equals(pairingTv)) {
                        pairingTv = null;
                        if (host == null && d.equals(expected)) waitForHost();
                    }
                    // Encrypted CCC writes can precede the final system bond broadcast.
                    saveSubscription(d);
                    update(checkState(), "HOST_BONDED PEER=" + peerId(d));
                } else if (Build.VERSION.SDK_INT >= 36 &&
                        BluetoothDevice.ACTION_ENCRYPTION_CHANGE.equals(i.getAction())
                        && i.getIntExtra(BluetoothDevice.EXTRA_TRANSPORT, -1) == BluetoothDevice.TRANSPORT_LE
                        && (isHost(d) || d.equals(expected))) {
                    boolean enabled = i.getBooleanExtra(BluetoothDevice.EXTRA_ENCRYPTION_ENABLED, false)
                            && i.getIntExtra(BluetoothDevice.EXTRA_ENCRYPTION_STATUS, -1) == 0;
                    if (enabled) encryptedPeers.add(d); else encryptedPeers.remove(d);
                    if (isHost(d)) {
                        update(checkState(), "LE_ENCRYPTION=" + enabled);
                    }
                    else Diagnostics.event("BLE_HID", "EXPECTED_LE_ENCRYPTION=" + enabled, -1);
                }
            }
        }
    };
    private void listenForSecurity() {
        if (listening) return;
        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= 36) filter.addAction(BluetoothDevice.ACTION_ENCRYPTION_CHANGE);
        try {
            if (Build.VERSION.SDK_INT >= 33)
                context.registerReceiver(securityReceiver, filter, "android.permission.BLUETOOTH_PRIVILEGED",
                        null, Context.RECEIVER_EXPORTED);
            else context.registerReceiver(securityReceiver, filter, "android.permission.BLUETOOTH_PRIVILEGED", null);
            listening = true;
        } catch (RuntimeException error) {
            Diagnostics.event("BLE_HID", "SECURITY_RECEIVER_UNAVAILABLE", -1);
        }
    }

    private boolean isHost(BluetoothDevice d) { return host != null && host.equals(d); }
    private boolean bonded() {
        try { return host != null && host.getBondState() == BluetoothDevice.BOND_BONDED; }
        catch (RuntimeException ignored) { return false; }
    }
    private boolean authorized() { return host != null && host.equals(approved) && bonded(); }
    public synchronized BluetoothDevice candidate() { return bonded() ? host : null; }
    /** Activity may keep its screen awake only during a bounded connection window. */
    public synchronized boolean connectionPending() {
        if (!foreground || server == null) return false;
        if (host != null) return !bonded() || !authorized() || !subscribed || !encryptedPeers.contains(host);
        return !ready || advertising != null || reconnectPending != null
                || refreshTarget != null || directRetryTarget != null;
    }

    public synchronized String checkState() {
        if (host != null) {
            if (!bonded()) return "BLE linked · complete system pairing";
            if (!authorized()) return "BLE bonded · approve host";
            if (!subscribed) {
                if (subscriptionKnown) return "BLE notifications disabled by host";
                return encryptedPeers.contains(host) ? "BLE encrypted · waiting for HID subscription"
                        : "BLE bonded · waiting for encryption and HID";
            }
            if (!encryptedPeers.contains(host)) return "BLE encryption unconfirmed · Reconnect BLE";
            if (suspended) return "BLE host suspended";
            return "BLE HID connected";
        }
        if (refreshTarget != null) return "Refreshing saved Bluetooth link…";
        if (advertising != null) return expected == null ? "BLE visible · pair from TV"
                : "Waiting for paired host · …:" + peerId(expected);
        return ready ? "BLE ready · Make visible" : "BLE unavailable · Retry BLE";
    }
    public synchronized void approve(BluetoothDevice candidate) throws IOException {
        if (!foreground || !isHost(candidate) || !bonded()) throw new IOException("No bonded BLE host to approve.");
        approved = candidate;
        expected = candidate;
        saveCurrentHost(candidate);
        update(checkState(), "HOST_APPROVED SUBSCRIBED=" + subscribed + " SAVED=true");
    }

    /** Migration-only recovery for a known previously working host whose CCC
     * was overwritten by a pre-multi-host build. Never override an actual CCC
     * write or a known disabled subscription. The user must confirm the prior
     * subscription explicitly, and encryption/bond gates still apply. */
    public synchronized boolean canRestorePreviousSubscription(BluetoothDevice d) {
        return foreground && isHost(d) && bonded() && !subscriptionKnown;
    }
    public synchronized void restorePreviousSubscription(BluetoothDevice d) throws IOException {
        if (!canRestorePreviousSubscription(d))
            throw new IOException("No eligible bonded host with missing subscription history.");
        approved = d; expected = d; subscriptionKnown = true; subscribed = true;
        saveCurrentHost(d);
        update(checkState(), "HOST_CCC_USER_RECOVERED SAVED=true");
    }

    private void clearPeer() {
        if (host != null) {
            connectedPeers.remove(host);
            encryptedPeers.remove(host);
        }
        host = null; approved = null; subscribed = false; subscriptionKnown = false; suspended = false;
        waitingNotification = false; notificationResult = -1; mtu = 23;
        lastInput = BleHidProtocol.neutral();
        notifyAll();
    }
    public synchronized void disconnect() {
        cancelRefresh();
        cancelPendingReconnect();
        stopAds();
        directTried = false;
        BluetoothDevice target = host;
        if (target == null) {
            status.accept("BLE stopped · Reconnect BLE");
            return;
        }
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
        if (!foreground || disposed) return;
        foreground = false;
        cancelRefresh();
        stopAds();
        cancelPendingReconnect();
        if (server == null) return;
        long delay = BleSessionPolicy.backgroundMillis(authorized(), subscribed, encryptedPeers.contains(host));
        backgroundDeadline = Diagnostics.now() + delay;
        Diagnostics.event("BLE_HID", "BACKGROUND TARGET=" + peerId(expected) + " GRACE_MS=" + delay, -1);
        timer.postDelayed(backgroundExpiry, delay);
    }
    private synchronized void expireBackground() {
        if (foreground || backgroundDeadline == 0) return;
        Diagnostics.event("BLE_HID", "BACKGROUND_EXPIRED", -1);
        closeSession();
    }
    public synchronized void close() {
        disposed = true; foreground = false;
        closeSession();
    }
    private void closeSession() {
        backgroundDeadline = 0;
        cancelRefresh();
        stopAds();
        cancelPendingReconnect();
        if (listening) {
            listening = false;
            try { context.unregisterReceiver(securityReceiver); } catch (RuntimeException ignored) {}
        }
        connectedPeers.clear(); encryptedPeers.clear(); expected = null; pairingTv = null;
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
                    Diagnostics.event("BLE_GATT", "STATE=" + state + " STATUS=" + result + " MATCH=" + isHost(d)
                            + " PEER=" + peerId(d) + " TARGET=" + peerId(expected)
                            + " BONDED=" + isBonded(d) + " REMEMBERED=" + remembered(d), -1);
                    if (d.equals(refreshTarget)) {
                        if (state == BluetoothProfile.STATE_DISCONNECTED) {
                            connectedPeers.remove(d);
                            encryptedPeers.remove(d);
                            timer.removeCallbacks(refreshResume);
                            timer.postDelayed(refreshResume, REFRESH_AFTER_DISCONNECT_MS);
                            Diagnostics.event("BLE_HID", "SECURITY_REFRESH_DISCONNECTED", -1);
                        }
                        // Ignore a stale CONNECTED notification during the cooldown.
                        // A fresh encrypted attribute request can still attach the expected host.
                        return;
                    }
                    if (state == BluetoothProfile.STATE_CONNECTED && result == BluetoothGatt.GATT_SUCCESS) {
                        if (connectedPeers.size() < 32 || d.equals(expected)) connectedPeers.add(d);
                        if (isHost(d)) return;
                        boolean selected = d.equals(expected) && (isBonded(d)
                                || (d.equals(pairingTv) && foreground && advertising != null));
                        if (host != null || !ready || (!selected &&
                                (expected != null || !foreground || advertising == null))) {
                            Diagnostics.event("BLE_GATT", "PEER_DEFERRED SELECTED=" + selected
                                    + " READY=" + ready + " PEER=" + peerId(d)
                                    + " TARGET=" + peerId(expected), -1);
                            return;
                        }
                        attach(d, selected ? "EXPECTED" : "DISCOVERY");
                    } else {
                        connectedPeers.remove(d);
                        encryptedPeers.remove(d);
                        if (d.equals(reconnectPending)) {
                            reconnectPending = null;
                            timer.removeCallbacks(reconnectExpiry);
                        }
                        if (isHost(d) && (state == BluetoothProfile.STATE_DISCONNECTED || result != BluetoothGatt.GATT_SUCCESS)) {
                            update("BLE disconnected · Reconnect paired host", "LINK_DISCONNECTED STATUS=" + result
                                    + " CONNECTED_MS=" + elapsed());
                            clearPeer();
                        }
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
                    noteSecureTraffic(d);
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
                    noteSecureTraffic(d);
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
                    noteSecureTraffic(d);
                    int result = REQUEST_NOT_SUPPORTED;
                    if (isHost(d) && desc.getUuid().equals(BleHidProtocol.CCC) && !prepared && offset == 0) {
                        if (BleHidProtocol.validCcc(value)) {
                            subscribed = value[0] == 1; subscriptionKnown = true;
                            result = BluetoothGatt.GATT_SUCCESS;
                            saveSubscription(d);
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
                    noteSecureTraffic(d);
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
                + " STATUS=" + result + " PEER=" + peerId(d) + " TARGET=" + peerId(expected), -1);
        respond(d, request, result, offset, chunk);
    }
    private void respond(BluetoothDevice d, int request, int result, int offset, byte[] data) {
        try { if (!server.sendResponse(d, request, result, offset, data)) Diagnostics.event("BLE_GATT", "RESPONSE_REJECTED", -1); }
        catch (RuntimeException ignored) { Diagnostics.event("BLE_GATT", "RESPONSE_ERROR", -1); }
    }

    @Override public String name() { return "Bluetooth LE HID"; }
    @Override public Set<RemoteKey> capabilities() { return HidReports.Mode.GAMEPAD.capabilities(); }
    @Override public synchronized void ping() throws IOException {
        if (!foreground || server == null || !authorized() || !subscribed || suspended || !encryptedPeers.contains(host)) {
            Diagnostics.event("BLE_HID", "KEY_BLOCKED HOST=" + (host != null) + " FOREGROUND=" + foreground + " BONDED=" + bonded()
                    + " APPROVED=" + authorized() + " SUBSCRIBED=" + subscribed + " SUSPENDED=" + suspended
                    + " ENCRYPTED_SEEN=" + encryptedPeers.contains(host), -1);
            throw new IOException("BLE host not ready · approve bonded host.");
        }
    }

    /** Called only by the remote worker; one in-flight notification, bounded wait. */
    @SuppressWarnings("deprecation")
    private synchronized void notifyInput(BluetoothDevice d, byte[] value, boolean release) throws IOException {
        if (server == null || !isHost(d) || !authorized() || !subscribed || !encryptedPeers.contains(d) || waitingNotification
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
