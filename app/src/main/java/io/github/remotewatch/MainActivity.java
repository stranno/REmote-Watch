package io.github.remotewatch;

import android.app.Activity;
import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.le.ScanResult;
import io.github.remotewatch.bluetooth.BleTvScan;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import io.github.remotewatch.bluetooth.HidBackend;
import io.github.remotewatch.bluetooth.BleHidBackend;
import io.github.remotewatch.bluetooth.BluetoothHostDiscovery;
import io.github.remotewatch.core.Diagnostics;
import io.github.remotewatch.core.HidReports;
import io.github.remotewatch.firetv.FireTvDiscovery;
import java.util.List;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import io.github.remotewatch.core.Protocol;
import io.github.remotewatch.core.RemoteBackend;
import io.github.remotewatch.core.RemoteKey;
import io.github.remotewatch.firetv.DeviceStore;
import io.github.remotewatch.firetv.FireTvBackend;
import io.github.remotewatch.firetv.WifiSession;
import io.github.remotewatch.googletv.GoogleTvBackend;
import io.github.remotewatch.googletv.GoogleTvPairing;
import io.github.remotewatch.googletv.GoogleTvDiscovery;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import javax.net.ssl.SSLHandshakeException;

public final class MainActivity extends Activity {
    private static final int BG = Color.rgb(16, 18, 22);
    private static final int PANEL = Color.rgb(37, 45, 54);
    private static final int ACCENT = Color.rgb(120, 216, 197);
    private static final int MUTED = Color.rgb(167, 181, 190);
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayList<Button> buttons = new ArrayList<>();
    private boolean busy;
    private LinearLayout content;
    private TextView status;
    private DeviceStore store;
    private WifiSession wifi;
    private final Handler idleHandler = new Handler(Looper.getMainLooper());
    private static final long WIFI_IDLE_MS = 45_000L;
    private static final long DEBUG_WIFI_MS = 10 * 60_000L;
    private boolean debugWifi;
    private long debugWifiUntil;
    private final Runnable wifiIdleRelease = () -> {
        if (!busy && !debugWifi && wifi != null && this.pendingGooglePair == null) {
            closeGoogleRemote();
            wifi.releaseIdle();
        }
    };
    private final Runnable debugWifiExpiry = () -> {
        if (debugWifi) {
            Diagnostics.event("WIFI_DEBUG", "EXPIRED", -1);
            setDebugWifi(false);
        }
    };
    private RemoteBackend backend;
    private HidBackend hid;
    private BleHidBackend ble;
    private static final long BLE_WAKE_WINDOW_MS = 60_000L;
    private boolean bleWaitingEpisode, bleWakePinned;
    private final Runnable bleWakeExpiry = () -> {
        if (bleWakePinned) {
            bleWakePinned = false;
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            Diagnostics.event("BLE_WAKE", "WINDOW_EXPIRED", -1);
        }
    };
    private HidReports.Mode hidMode = HidReports.Mode.STANDARD;
    private static final int BT_CONNECT = 21, BT_ADVERTISE = 22, BT_VISIBLE_RESULT = 23, BT_SCAN = 24, BT_BLE = 25, BT_TV_SCAN = 26;
    private BleTvScan tvScan;
    private static final int BT_DIRECT = 27;
    private DirectLeTest directLeTest;
    private BluetoothHostDiscovery hostDiscovery;
    private static final int BT_AUDIO_TRIAL = 29;
    private static final int BT_VISIBLE_SECONDS = 120;
    private boolean discoverablePending, visibilityPermissionAsked;
    private final Runnable finishPairingWindow = () -> {
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Diagnostics.event("HID_PAIR_WINDOW", "ENDED", -1);
    };
    private DeviceStore.Device device;
    private DeviceStore.State registry = new DeviceStore.State(java.util.Collections.emptyList(), null);
    private GoogleTvPairing pendingGooglePair;
    private AlertDialog googlePairDialog;
    private final Runnable googlePairExpiry = () -> cancelGooglePair("Pairing expired. Request a new code.");
    private boolean activityStarted;
    private Set<RemoteKey> keys = FireTvBackend.basicKeys();

    @Override public void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        Diagnostics.enable(getPreferences(MODE_PRIVATE).getBoolean("dbg", true));
        hidMode = HidReports.Mode.fromPreference(getPreferences(MODE_PRIVATE).getString("hid_mode", "STANDARD"));
        Diagnostics.event("APP", "START", -1);
        store = new DeviceStore(getApplicationContext());
        wifi = new WifiSession(getApplicationContext());
        showSetup();
        run("Loading pairing…", store::load, saved -> {
            applyRegistry(saved, true);
        });
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void screen(String title) {
        buttons.clear();
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setBackgroundColor(BG);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        content.setPadding(dp(18), dp(20), dp(18), dp(24));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        setContentView(scroll);
        TextView heading = label(title, 14, ACCENT);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        content.addView(heading, new LinearLayout.LayoutParams(-1, -2));
    }

    private TextView label(String text, int sp, int color) {
        TextView item = new TextView(this);
        item.setText(text);
        item.setTextSize(sp);
        item.setTextColor(color);
        item.setGravity(Gravity.CENTER);
        item.setPadding(dp(2), dp(2), dp(2), dp(2));
        return item;
    }

    private void addStatus(String text) {
        status = label(text, 11, MUTED);
        status.setMinHeight(dp(34));
        content.addView(status, new LinearLayout.LayoutParams(-1, -2));
    }

    private void setStatus(String text) {
        if (status != null) status.setText(text);
    }

    private RippleDrawable surface(int fill, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(fill);
        background.setCornerRadius(dp(radius));
        return new RippleDrawable(ColorStateList.valueOf(0x4478D8C5), background, null);
    }

    private Button button(String text, String description, boolean primary, Runnable click) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(primary ? BG : Color.WHITE);
        b.setContentDescription(description);
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setBackground(surface(primary ? ACCENT : PANEL, 18));
        b.setOnClickListener(v -> click.run());
        b.setEnabled(!busy);
        buttons.add(b);
        return b;
    }

    private void fullButton(String text, Runnable click) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(46));
        lp.setMargins(dp(7), dp(4), dp(7), dp(4));
        content.addView(button(text, text, false, click), lp);
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        content.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    private boolean bluetoothBackend(RemoteBackend target) {
        return target instanceof HidBackend || target instanceof BleHidBackend;
    }

    private void key(LinearLayout row, String text, String description, RemoteKey action, boolean primary) {
        if (bluetoothBackend(backend) && !keys.contains(action)) return;
        Button b = button(text, description, primary, () -> send(action));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(46), dp(46));
        lp.setMargins(dp(2), dp(2), dp(2), dp(2));
        row.addView(b, lp);
    }

    private void showSetup() {
        screen("REmote Watch");
        addStatus("Choose a device or pair a TV.");
        fullButton("My devices (" + registry.devices().size() + ")", this::chooseDevice);
        fullButton("Add device", this::addDevice);
        fullButton("Bluetooth HID (experimental)", this::enterHid);
        fullButton("Bluetooth LE (experimental)", this::enterBle);
        fullButton("Direct LE test", this::testDirectLe);
        fullButton("Audio-first test", this::openAudioTrial);
        fullButton("DBG", this::showDebug);
    }

    private void showRemote() {
        if (device == null || backend == null || bluetoothBackend(backend)) { showSetup(); return; }
        screen(device.name() + " ▾");
        View heading = content.getChildAt(0);
        heading.setContentDescription(device.name() + " · Switch device");
        heading.setOnClickListener(v -> { if (!busy) chooseDevice(); });
        addStatus(device.typeLabel() + " · " + device.ip());
        addControls();
        fullButton("Switch device", this::chooseDevice);
        fullButton("Check connection", this::checkConnection);
        fullButton("Add device", this::addDevice);
        fullButton("Rename device", this::renameDevice);
        fullButton("Change IP", () -> askIp(device.kind(), device.name(), true));
        fullButton("Re-pair this TV", () -> pairAtIp(device.kind(), device.ip(), device.name()));
        fullButton("Forget device", () -> {
            DeviceStore.Device selected = device;
            new AlertDialog.Builder(this).setTitle("Forget " + selected.name() + "?")
                    .setMessage("Remove only this watch's saved pairing. Other devices are kept.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Forget", (dialog, which) -> run("Forgetting device…",
                            () -> store.forget(selected.id()), state -> applyRegistry(state, true))).show();
        });
        fullButton("Experimental Bluetooth", () -> new AlertDialog.Builder(this)
                .setTitle("Experimental")
                .setItems(new String[]{"Classic HID", "BLE HID", "Audio-first test", "Direct LE test"}, (d, i) -> {
                    if (i == 0) enterHid(); else if (i == 1) enterBle();
                    else if (i == 2) openAudioTrial(); else testDirectLe();
                }).setNegativeButton("Cancel", null).show());
        fullButton("DBG", this::showDebug);
    }

    private void chooseDevice() {
        List<DeviceStore.Device> choices = registry.devices();
        if (choices.isEmpty()) { addDevice(); return; }
        String[] labels = new String[choices.size() + 1];
        for (int i = 0; i < choices.size(); i++) {
            DeviceStore.Device d = choices.get(i);
            labels[i] = (device != null && device.id().equals(d.id()) ? "● " : "") + d.label();
        }
        labels[choices.size()] = "+ Add device";
        new AlertDialog.Builder(this).setTitle("My devices").setItems(labels, (dialog, i) -> {
            if (i == choices.size()) addDevice();
            else selectDevice(choices.get(i));
        }).setNegativeButton("Cancel", null).show();
    }

    private void selectDevice(DeviceStore.Device selected) {
        run("Selecting device…", () -> store.select(selected.id()), state -> applyRegistry(state, true));
    }

    private void addDevice() {
        new AlertDialog.Builder(this).setTitle("Add device")
                .setItems(new String[]{"Discover Fire TV", "Discover Google TV", "Fire TV · manual IP", "Google TV · manual IP"},
                        (d, i) -> {
                            if (i == 0) discover();
                            else if (i == 1) discoverGoogle();
                            else askIp(i == 2 ? DeviceStore.Kind.FIRE_TV : DeviceStore.Kind.GOOGLE_TV, null, false);
                        }).setNegativeButton("Cancel", null).show();
    }

    private void renameDevice() {
        DeviceStore.Device selected = device;
        if (selected == null) return;
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setText(selected.name());
        name.setSelectAllOnFocus(true);
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(50)});
        new AlertDialog.Builder(this).setTitle("Device name").setView(name)
                .setNegativeButton("Cancel", null).setPositiveButton("Save", (d, w) -> {
                    DeviceStore.Device renamed = selected.withName(name.getText().toString());
                    run("Saving name…", () -> store.update(renamed), state -> applyRegistry(state, true));
                }).show();
    }

    private void closeGoogleRemote() {
        if (backend instanceof GoogleTvBackend google) google.close();
    }

    private void applyRegistry(DeviceStore.State state, boolean check) {
        registry = state;
        DeviceStore.Device active = state.active();
        if (active == null) {
            closeGoogleRemote();
            device = null;
            backend = null;
            keys = FireTvBackend.basicKeys();
            showSetup();
            return;
        }
        activate(active);
        if (check) checkConnection();
    }

    private void addControls() {
        key(row(), "▲", "Up", RemoteKey.UP, false);
        LinearLayout middle = row();
        key(middle, "◀", "Left", RemoteKey.LEFT, false);
        key(middle, "OK", "Select", RemoteKey.OK, true);
        key(middle, "▶", "Right", RemoteKey.RIGHT, false);
        key(row(), "▼", "Down", RemoteKey.DOWN, false);
        LinearLayout bottom = row();
        key(bottom, "↶", "Back", RemoteKey.BACK, false);
        key(bottom, "⌂", "Home", RemoteKey.HOME, false);
        key(bottom, "☰", "Options", RemoteKey.MENU, false);
        if (!bluetoothBackend(backend) || keys.contains(RemoteKey.PLAY_PAUSE))
            key(row(), "⏯", "Play or pause", RemoteKey.PLAY_PAUSE, false);
        if (keys.contains(RemoteKey.VOLUME_UP)) {
            LinearLayout volume = row();
            key(volume, "−", "Volume down", RemoteKey.VOLUME_DOWN, false);
            key(volume, "♪", "Mute", RemoteKey.MUTE, false);
            key(volume, "+", "Volume up", RemoteKey.VOLUME_UP, false);
        }
    }

    private void requestDebugWifi() {
        try {
            wifi.requestDebugLease();
        } catch (java.io.IOException error) {
            Diagnostics.event("WIFI_DEBUG", "REQUEST_FAILED", -1);
        }
    }

    private void setDebugWifi(boolean keep) {
        idleHandler.removeCallbacks(debugWifiExpiry);
        idleHandler.removeCallbacks(wifiIdleRelease);
        debugWifi = keep;
        if (keep) {
            debugWifiUntil = Diagnostics.now() + DEBUG_WIFI_MS;
            Diagnostics.event("WIFI_DEBUG", "ENABLED_10_MIN", -1);
            requestDebugWifi();
            idleHandler.postDelayed(debugWifiExpiry, DEBUG_WIFI_MS);
        } else {
            debugWifiUntil = 0;
            Diagnostics.event("WIFI_DEBUG", "DISABLED", -1);
            if (!busy && bluetoothBackend(backend)) wifi.releaseIdle();
            else scheduleIdleRelease();
        }
    }

    private String debugText() {
        long secondsLeft = debugWifi ? Math.max(0, (debugWifiUntil - Diagnostics.now() + 999) / 1000) : 0;
        return "Wi-Fi debug lease: " + (debugWifi ? "ON (" + secondsLeft + " s left)" : "OFF")
                + "\nWi-Fi state: " + wifi.debugState() + "\n\n" + Diagnostics.snapshot();
    }

    private void showDebug() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(9), dp(2), dp(9), dp(4));
        CheckBox lease = new CheckBox(this);
        lease.setText("Keep Wi-Fi active (10 min)");
        lease.setTextSize(12);
        lease.setTextColor(Color.WHITE);
        lease.setChecked(debugWifi);
        lease.setEnabled(Diagnostics.enabled());
        panel.addView(lease);
        TextView log = label(debugText(), 10, Color.WHITE);
        log.setTypeface(Typeface.MONOSPACE);
        log.setGravity(Gravity.START);
        panel.addView(log);
        lease.setOnCheckedChangeListener((view, checked) -> {
            setDebugWifi(checked);
            log.setText(debugText());
        });
        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        new AlertDialog.Builder(this).setTitle("DBG")
                .setView(scroll)
                .setNeutralButton(Diagnostics.enabled() ? "Disable" : "Enable", (d, w) -> {
                    boolean next = !Diagnostics.enabled();
                    if (!next && debugWifi) setDebugWifi(false);
                    Diagnostics.enable(next);
                    getPreferences(MODE_PRIVATE).edit().putBoolean("dbg", next).apply();
                    showDebug();
                })
                .setNegativeButton("Refresh", (d, w) -> showDebug())
                .setPositiveButton("Close", null).show();
    }

    private void discover() {
        run("Discovering DIAL devices…", () -> FireTvDiscovery.scan(wifi), candidates -> {
            if (candidates.isEmpty()) {
                setStatus("No DIAL replies · try manual IP.");
                return;
            }
            String[] labels = new String[candidates.size()];
            for (int i = 0; i < labels.length; i++) labels[i] = candidates.get(i).label();
            setStatus("Found " + candidates.size() + " DIAL devices.");
            new AlertDialog.Builder(this).setTitle("Choose Fire TV")
                    .setItems(labels, (d, i) -> {
                        String ip = candidates.get(i).ip;
                        DeviceStore.Device previous = registry.at(DeviceStore.Kind.FIRE_TV, ip);
                        if (previous != null) selectDevice(previous);
                        else pairAtIp(DeviceStore.Kind.FIRE_TV, ip, candidates.get(i).name);
                    }).setNegativeButton("Cancel", null).show();
        });
    }

    private void discoverGoogle() {
        run("Discovering Google TV…", () -> GoogleTvDiscovery.scan(getApplicationContext(), wifi), candidates -> {
            if (candidates.isEmpty()) {
                setStatus("No Google TV found · try manual IP.");
                return;
            }
            String[] labels = new String[candidates.size()];
            for (int i = 0; i < labels.length; i++) labels[i] = candidates.get(i).label();
            new AlertDialog.Builder(this).setTitle("Choose Google TV").setItems(labels, (d, i) -> {
                GoogleTvDiscovery.Candidate candidate = candidates.get(i);
                DeviceStore.Device previous = registry.at(DeviceStore.Kind.GOOGLE_TV, candidate.ip());
                if (previous != null) selectDevice(previous);
                else pairAtIp(DeviceStore.Kind.GOOGLE_TV, candidate.ip(), candidate.name());
            }).setNegativeButton("Cancel", null).show();
        });
    }

    private boolean hasPermission(String permission) {
        return Build.VERSION.SDK_INT < 31 || checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void openAudioTrial() {
        if (busy) return;
        cancelHostScan();
        endPairingWindow();
        endBleWakeWindow();
        if (hid != null) { hid.close(); hid = null; }
        if (ble != null) { ble.close(); ble = null; }
        closeGoogleRemote();
        backend = null;
        if (debugWifi) setDebugWifi(false);
        wifi.releaseIdle();
        // Native audio pairing must take place WITHOUT our HID/GATT advertised.
        showSetup();
        startActivityForResult(new Intent(this, AudioPairActivity.class), BT_AUDIO_TRIAL);
    }

    private void enterHid() {
        if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, BT_CONNECT);
            return;
        }
        cancelHostScan();
        endPairingWindow();
        visibilityPermissionAsked = false;
        if (hid != null) hid.close();
        endBleWakeWindow();
        if (ble != null) { ble.close(); ble = null; }
        closeGoogleRemote();
        if (!debugWifi) wifi.releaseIdle();
        hid = new HidBackend(this, hidMode, message -> runOnUiThread(() -> {
            if (hid != null && backend == hid && !isDestroyed() && !busy) setStatus(message);
        }));
        backend = hid;
        renderHid("Experimental · registering…");
        hid.open();
    }

    private void renderHid(String message) {
        keys = hidMode.capabilities();
        screen("Bluetooth HID");
        addStatus(message);
        fullButton("Profile: " + hidMode.label, this::chooseHidMode);
        addControls();
        fullButton("Make discoverable", this::makeDiscoverable);
        fullButton("Scan Bluetooth hosts", this::scanBluetoothHosts);
        fullButton("Connect paired host", this::chooseHost);
        fullButton("Check HID state", () -> {
            if (hid != null) setStatus(hid.checkState());
        });
        fullButton("Disconnect host", () -> {
            HidBackend target = hid;
            if (target != null) run("Disconnecting…", () -> { target.disconnect(); return true; },
                    ignored -> setStatus("Disconnect requested."));
        });
        fullButton("Retry HID", this::enterHid);
        fullButton("Audio-first test", this::openAudioTrial);
        fullButton("Return to Wi-Fi", this::leaveHid);
        fullButton("DBG", this::showDebug);
    }

    private void chooseHidMode() {
        if (busy || hid == null || discoverablePending) return;
        HidReports.Mode[] modes = HidReports.Mode.values();
        String[] names = new String[modes.length];
        for (int i = 0; i < modes.length; i++) names[i] = modes[i].label;
        new AlertDialog.Builder(this).setTitle("HID profile")
                .setSingleChoiceItems(names, hidMode.ordinal(), (dialog, index) -> {
                    dialog.dismiss();
                    HidReports.Mode next = modes[index];
                    if (next == hidMode) return;
                    cancelHostScan();
                    endPairingWindow();
                    try {
                        hid.selectMode(next);
                        hidMode = next;
                        getPreferences(MODE_PRIVATE).edit().putString("hid_mode", next.name()).apply();
                        renderHid(hid.checkState());
                    } catch (java.io.IOException error) {
                        setStatus(error.getMessage());
                    } catch (RuntimeException error) {
                        Diagnostics.failure("HID_PROFILE", error, Diagnostics.now());
                        setStatus("Profile switch failed · Retry HID");
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    private void leaveHid() {
        cancelHostScan();
        endPairingWindow();
        if (hid != null) hid.close();
        hid = null;
        backend = null;
        keys = FireTvBackend.basicKeys();
        if (device != null) {
            activate(device);
            checkConnection();
        } else showSetup();
    }

    private void testDirectLe() {
        if (!activityStarted || busy || ble != null || hid != null) return;
        if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, BT_DIRECT);
            return;
        }
        directLeTest = new DirectLeTest(this);
        directLeTest.show();
    }

    private void enterBle() {
        if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)
                || !hasPermission(Manifest.permission.BLUETOOTH_ADVERTISE)) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_ADVERTISE}, BT_BLE);
            return;
        }
        cancelHostScan();
        endPairingWindow();
        if (hid != null) { hid.close(); hid = null; }
        endBleWakeWindow();
        if (ble != null) ble.close();
        closeGoogleRemote();
        if (!debugWifi) wifi.releaseIdle();
        ble = new BleHidBackend(this, message -> runOnUiThread(() -> {
            if (ble != null && backend == ble && !isDestroyed()) {
                if (!busy) setStatus(message);
                updateBleWakeWindow();
            }
        }));
        backend = ble;
        keys = ble.capabilities();
        screen("Bluetooth LE HID");
        addStatus("Experimental · gamepad");
        fullButton("Reconnect BLE", () -> {
            if (ble != null) { endBleWakeWindow(); ble.reconnectRemembered(); updateBleWakeWindow(); }
        });
        fullButton("Find TV via BLE", this::scanBleTvs);
        fullButton("Choose paired BLE host", this::chooseBleHost);
        fullButton("Pair another BLE host", () -> {
            if (ble != null) { endBleWakeWindow(); ble.pairAnother(); updateBleWakeWindow(); }
        });
        fullButton("Approve bonded host", this::approveBleHost);
        fullButton("Recover prior HID subscription", this::recoverBleSubscription);
        addControls();
        fullButton("Check BLE state", () -> { if (ble != null) setStatus(ble.checkState()); });
        fullButton("Disconnect host", () -> { if (ble != null) ble.disconnect(); });
        fullButton("Retry BLE", this::enterBle);
        fullButton("Forget selected BLE approval", () -> new AlertDialog.Builder(this)
                .setTitle("Forget selected BLE host?")
                .setMessage("Other approved hosts and system pairing are not removed.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Forget", (dialog, which) -> { if (ble != null) ble.forgetApproval(); }).show());
        fullButton("Audio-first test", this::openAudioTrial);
        fullButton("Return to Wi-Fi", this::leaveBle);
        fullButton("DBG", this::showDebug);
        ble.open();
    }

    private void scanBleTvs() {
        if (ble == null || busy || tvScan != null) return;
        if (!hasScanPermission()) {
            requestPermissions(new String[]{Build.VERSION.SDK_INT >= 31 ? Manifest.permission.BLUETOOTH_SCAN
                    : Manifest.permission.ACCESS_FINE_LOCATION}, BT_TV_SCAN);
            return;
        }
        BleHidBackend target = ble;
        setBusy(true);
        setStatus("Looking for BLE TVs · 12 s");
        tvScan = new BleTvScan((results, error) -> {
            tvScan = null;
            setBusy(false);
            if (target != ble || !activityStarted || isFinishing() || isDestroyed()) return;
            if (error != null) { setStatus(error); return; }
            try { showBleTvs(target, results); }
            catch (RuntimeException e) { setStatus("BLE results unavailable · check permissions"); }
        });
        android.bluetooth.BluetoothManager manager = getSystemService(android.bluetooth.BluetoothManager.class);
        tvScan.start(manager == null ? null : manager.getAdapter());
    }

    private void showBleTvs(BleHidBackend target, List<ScanResult> results) {
        List<String> labels = new ArrayList<>();
        List<ScanResult> choices = new ArrayList<>();
        int connectable = 0, saved = 0;
        for (ScanResult result : results) {
            BluetoothDevice d = result.getDevice();
            boolean known = target.isRemembered(d);
            boolean paired = d.getBondState() == BluetoothDevice.BOND_BONDED;
            String name = BleTvScan.advertisedName(result);
            if (name == null) name = d.getName();
            if (name == null || name.trim().isEmpty()) name = "Unnamed";
            name = name.replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").trim();
            if (name.length() > 40) name = name.substring(0, 40);
            String address = d.getAddress();
            String suffix = address.substring(address.length() - 5);
            if (result.isConnectable()) connectable++;
            if (known) saved++;
            if (!result.isConnectable() && !paired) continue;
            int index = known ? 0 : choices.size();
            labels.add(index, (known ? "Saved · " : paired ? "Paired · " : "") + name
                    + "\n…" + suffix + (result.isConnectable() ? " · Connectable" : " · Broadcast only"));
            choices.add(index, result);
            if (known) Diagnostics.event("BLE_TV_SCAN", "SAVED=" + suffix
                    + " CONNECTABLE=" + result.isConnectable(), -1);
        }
        Diagnostics.event("BLE_TV_SCAN", "TOTAL=" + results.size() + " CONNECTABLE=" + connectable
                + " SAVED=" + saved, -1);
        setStatus("BLE scan · " + connectable + " connectable · " + saved + " saved");
        if (choices.isEmpty()) return;
        new AlertDialog.Builder(this).setTitle("BLE devices")
                .setItems(labels.toArray(new String[0]), (dialog, i) -> {
                    if (target != ble || !activityStarted) return;
                    ScanResult result = choices.get(i);
                    if (!result.isConnectable()) { setStatus("Broadcast only · cannot pair"); return; }
                    confirmBleTv(target, result.getDevice());
                }).setNegativeButton("Close", null).show();
    }

    private void confirmBleTv(BleHidBackend target, BluetoothDevice d) {
        try {
            if (d.getBondState() != BluetoothDevice.BOND_NONE) {
                setStatus("Already paired or pairing · use Choose paired BLE host");
                return;
            }
            new AlertDialog.Builder(this).setTitle("Pair from watch?")
                    .setMessage(d.getAddress() + "\nOnly select your TV. Android chooses the transport"
                            + " and may pair audio. Check the code on both screens.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Pair", (dialog, which) -> {
                        if (ble != target || !activityStarted) return;
                        try { target.pairScannedTv(d); }
                        catch (java.io.IOException e) { setStatus(e.getMessage()); }
                    }).show();
        } catch (RuntimeException e) { setStatus("Check Bluetooth permissions"); }
    }

    private void chooseBleHost() {
        BleHidBackend target = ble;
        if (target == null) return;
        try {
            List<BluetoothDevice> devices = target.pairedHosts();
            if (devices.isEmpty()) { setStatus("No paired hosts · pair from TV"); return; }
            String[] labels = new String[devices.size()];
            for (int i = 0; i < labels.length; i++) {
                BluetoothDevice d = devices.get(i);
                String name = d.getName();
                String type = d.getType() == BluetoothDevice.DEVICE_TYPE_LE ? "LE"
                        : d.getType() == BluetoothDevice.DEVICE_TYPE_DUAL ? "Dual"
                        : d.getType() == BluetoothDevice.DEVICE_TYPE_CLASSIC ? "Classic" : "?";
                labels[i] = (target.isRemembered(d) ? "Saved · " : "")
                        + (name == null ? "Bluetooth device" : name) + " · " + type
                        + " · " + d.getAddress();
            }
            new AlertDialog.Builder(this).setTitle("Choose paired BLE host")
                    .setItems(labels, (dialog, index) -> {
                        if (ble != target) return;
                        endBleWakeWindow();
                        try { target.reconnect(devices.get(index)); updateBleWakeWindow(); }
                        catch (java.io.IOException error) { setStatus(error.getMessage()); }
                    }).setNegativeButton("Cancel", null).show();
        } catch (RuntimeException error) { setStatus("Paired devices unavailable"); }
    }

    private void recoverBleSubscription() {
        BleHidBackend target = ble;
        if (target == null) return;
        BluetoothDevice candidate = target.candidate();
        if (!target.canRestorePreviousSubscription(candidate)) {
            setStatus("No missing subscription history to recover");
            return;
        }
        String name;
        try { name = candidate.getName(); }
        catch (RuntimeException error) { name = null; }
        new AlertDialog.Builder(this).setTitle("Restore prior HID subscription?")
                .setMessage((name == null ? "Connected Bluetooth device" : name) + " · " + candidate.getAddress()
                        + "\nOnly confirm if this exact, still-paired device previously worked in REmote Watch."
                        + "\nRestores the missing enabled subscription from older builds; it never overrides a known disabled CCC.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Restore", (dialog, which) -> {
                    if (ble != target) return;
                    try { target.restorePreviousSubscription(candidate); setStatus(target.checkState()); }
                    catch (java.io.IOException error) { setStatus(error.getMessage()); }
                }).show();
    }

    private void approveBleHost() {
        BleHidBackend target = ble;
        if (target == null) return;
        BluetoothDevice candidate = target.candidate();
        if (candidate == null) { setStatus(target.checkState()); return; }
        String name;
        try { name = candidate.getName(); }
        catch (RuntimeException error) { name = null; }
        new AlertDialog.Builder(this).setTitle("Approve BLE host?")
                .setMessage((name == null ? "Connected Bluetooth device" : name)
                        + "\nOnly approve the television or computer you just paired.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Approve", (dialog, which) -> {
                    if (ble != target) return;
                    try { target.approve(candidate); setStatus(target.checkState()); }
                    catch (java.io.IOException error) { setStatus(error.getMessage()); }
                }).show();
    }

    private void updateBleWakeWindow() {
        if (ble == null || backend != ble || !ble.connectionPending()) {
            endBleWakeWindow();
            return;
        }
        // Start once per waiting episode. Repeated state notifications must
        // not extend the window indefinitely.
        if (bleWaitingEpisode) return;
        bleWaitingEpisode = true;
        bleWakePinned = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        idleHandler.postDelayed(bleWakeExpiry, BLE_WAKE_WINDOW_MS);
        Diagnostics.event("BLE_WAKE", "WINDOW_STARTED SEC=60", -1);
    }

    private void endBleWakeWindow() {
        idleHandler.removeCallbacks(bleWakeExpiry);
        bleWaitingEpisode = false;
        if (bleWakePinned) {
            bleWakePinned = false;
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            Diagnostics.event("BLE_WAKE", "WINDOW_ENDED", -1);
        }
    }

    private void leaveBle() {
        endBleWakeWindow();
        if (ble != null) ble.close();
        ble = null; backend = null;
        keys = FireTvBackend.basicKeys();
        if (device != null) { activate(device); checkConnection(); }
        else showSetup();
    }

    private void endPairingWindow() {
        discoverablePending = false;
        idleHandler.removeCallbacks(finishPairingWindow);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void pairingWindow(int seconds) {
        idleHandler.removeCallbacks(finishPairingWindow);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // Keep only this foreground Activity awake, never a service or wake lock.
        idleHandler.postDelayed(finishPairingWindow, Math.max(1, Math.min(300, seconds)) * 1000L);
    }

    private void makeDiscoverable() {
        if (hid == null || discoverablePending) return;
        if (!hid.isRegistered()) {
            setStatus("Wait for HID ready or Retry HID.");
            return;
        }
        if (!hasPermission(Manifest.permission.BLUETOOTH_ADVERTISE)
                || (!hasPermission(Manifest.permission.BLUETOOTH_SCAN) && !visibilityPermissionAsked)) {
            visibilityPermissionAsked = true;
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_ADVERTISE,
                    Manifest.permission.BLUETOOTH_SCAN}, BT_ADVERTISE);
            return;
        }
        // The visibility query is optional if the separate scan permission was denied.
        if (!hasPermission(Manifest.permission.BLUETOOTH_SCAN)) {
            Diagnostics.event("HID_VISIBILITY", "SCAN_PERMISSION_NOT_GRANTED", -1);
        }
        launchDiscoverable();
    }

    private void launchDiscoverable() {
        if (hid == null || discoverablePending) return;
        try {
            Intent intent = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
            intent.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, BT_VISIBLE_SECONDS);
            discoverablePending = true;
            pairingWindow(BT_VISIBLE_SECONDS);
            Diagnostics.event("HID_DISCOVERABLE", "REQUEST", -1);
            startActivityForResult(intent, BT_VISIBLE_RESULT);
        } catch (RuntimeException error) {
            endPairingWindow();
            Diagnostics.event("HID_DISCOVERABLE", "UNAVAILABLE", -1);
            setStatus("Discoverable UI unavailable. Try system BT settings.");
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == BT_AUDIO_TRIAL) {
            if (resultCode == RESULT_OK && data != null) {
                String trial = data.getStringExtra("trial");
                getWindow().getDecorView().post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if ("media".equals(trial)) {
                        hidMode = HidReports.Mode.MEDIA_REMOTE;
                        getPreferences(MODE_PRIVATE).edit().putString("hid_mode", hidMode.name()).apply();
                        enterHid();
                    } else if ("standard".equals(trial)) {
                        hidMode = HidReports.Mode.STANDARD;
                        getPreferences(MODE_PRIVATE).edit().putString("hid_mode", hidMode.name()).apply();
                        enterHid();
                    } else if ("ble".equals(trial)) enterBle();
                });
            }
            return;
        }
        if (requestCode != BT_VISIBLE_RESULT) return;
        discoverablePending = false;
        if (hid == null) { endPairingWindow(); return; }
        if (resultCode > 0) {
            Diagnostics.event("HID_DISCOVERABLE", "ACCEPTED_SECONDS=" + resultCode, -1);
            pairingWindow(resultCode);
            String current = hid.checkState();
            setStatus("Visible for " + resultCode + " s · " + current);
        } else {
            endPairingWindow();
            Diagnostics.event("HID_DISCOVERABLE", "CANCELLED_OR_FAILED", -1);
            hid.checkState();
            setStatus("Visibility not confirmed. Retry or use paired host.");
        }
    }

    private boolean hasScanPermission() {
        String permission = Build.VERSION.SDK_INT >= 31 ? Manifest.permission.BLUETOOTH_SCAN
                : Manifest.permission.ACCESS_FINE_LOCATION;
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void scanBluetoothHosts() {
        if (busy || hid == null) return;
        if (!hid.isRegistered()) { setStatus("Wait for HID ready or Retry HID."); return; }
        if (hid.hasConnectedHost()) {
            setStatus("Disconnect HID host first (do not unpair).");
            return;
        }
        if (!hasScanPermission()) {
            requestPermissions(new String[]{Build.VERSION.SDK_INT >= 31 ? Manifest.permission.BLUETOOTH_SCAN
                    : Manifest.permission.ACCESS_FINE_LOCATION}, BT_SCAN);
            return;
        }
        endPairingWindow();
        final BluetoothHostDiscovery scan = new BluetoothHostDiscovery(this);
        hostDiscovery = scan;
        setBusy(true);
        setStatus("Scanning Bluetooth hosts…");
        // The bounded inquiry ends in at most 20 seconds; no wake lock or background scanning.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        try {
            scan.start(hosts -> {
                if (hostDiscovery != scan) return;
                hostDiscovery = null;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                setBusy(false);
                if (isFinishing() || isDestroyed() || hid == null) return;
                if (hosts.isEmpty()) {
                    setStatus("No Classic hosts found · make TV visible.");
                    return;
                }
                setStatus("Found " + hosts.size() + " Bluetooth hosts.");
                String[] labels = new String[hosts.size()];
                for (int i = 0; i < labels.length; i++) labels[i] = hosts.get(i).label();
                new AlertDialog.Builder(this).setTitle("Choose Bluetooth host")
                        .setItems(labels, (d, i) -> confirmScanHost(hosts.get(i)))
                        .setNegativeButton("Cancel", null).show();
            });
        } catch (Exception error) {
            cancelHostScan();
            setStatus(error instanceof java.io.IOException && error.getMessage() != null
                    ? error.getMessage() : "Bluetooth scan unavailable.");
        }
    }

    private void cancelHostScan() {
        if (tvScan != null) {
            tvScan.cancel();
            tvScan = null;
            setBusy(false);
        }
        BluetoothHostDiscovery scan = hostDiscovery;
        if (scan == null) return;
        hostDiscovery = null;
        scan.cancel();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setBusy(false);
    }

    private void confirmScanHost(BluetoothHostDiscovery.Host selected) {
        if (hid == null) return;
        final HidBackend target = hid;
        new AlertDialog.Builder(this)
                .setTitle(selected.bonded ? "Connect HID host?" : "Pair Bluetooth host?")
                .setMessage(selected.name + "\n" + selected.address + "\n\n"
                        + (selected.bonded ? "Connect only if this is your device."
                        : "Confirm any matching pairing prompt on both devices. "
                        + "After bonding, use Connect paired host."))
                .setNegativeButton("Cancel", null)
                .setPositiveButton(selected.bonded ? "Connect" : "Pair", (d, w) -> {
                    if (hid != target) return;
                    if (selected.bonded) {
                        run("Connecting host…", () -> {
                            target.connect(selected.device);
                            return true;
                        }, ignored -> setStatus("Connect requested."));
                    } else {
                        run("Requesting pairing…", () -> target.pair(selected.device),
                                this::setStatus);
                    }
                }).show();
    }

    private void chooseHost() {
        if (hid == null) return;
        try {
            List<BluetoothDevice> devices = new ArrayList<>(hid.bonded());
            if (devices.isEmpty()) { setStatus("No paired hosts · pair from TV."); return; }
            String[] labels = new String[devices.size()];
            for (int i = 0; i < labels.length; i++) {
                String name = devices.get(i).getName();
                labels[i] = (name == null ? "Bluetooth device" : name) + " · " + devices.get(i).getAddress();
            }
            new AlertDialog.Builder(this).setTitle("Choose paired TV / host")
                    .setItems(labels, (d, i) -> {
                        HidBackend target = hid;
                        if (target != null) run("Connecting host…", () -> {
                            target.connect(devices.get(i));
                            return true;
                        }, ignored -> setStatus("Connect requested."));
                    }).setNegativeButton("Cancel", null).show();
        } catch (Exception error) { setStatus("Paired devices unavailable."); }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == BT_DIRECT) {
            if (hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) testDirectLe();
            else setStatus("Bluetooth permission denied");
        } else if (requestCode == BT_BLE) {
            if (hasPermission(Manifest.permission.BLUETOOTH_CONNECT)
                    && hasPermission(Manifest.permission.BLUETOOTH_ADVERTISE)) enterBle();
            else setStatus("Bluetooth LE permission denied.");
        } else if (requestCode == BT_CONNECT) {
            if (hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) enterHid();
            else setStatus("Bluetooth connection permission denied.");
        } else if (requestCode == BT_ADVERTISE && hid != null) {
            Diagnostics.event("HID_PERMISSION", "ADVERTISE=" + hasPermission(Manifest.permission.BLUETOOTH_ADVERTISE)
                    + " SCAN=" + hasPermission(Manifest.permission.BLUETOOTH_SCAN), -1);
            if (hasPermission(Manifest.permission.BLUETOOTH_ADVERTISE)) launchDiscoverable();
            else setStatus("Bluetooth visibility permission denied.");
        } else if (requestCode == BT_TV_SCAN && ble != null) {
            if (hasScanPermission()) scanBleTvs();
            else setStatus("BLE scan permission denied.");
        } else if (requestCode == BT_SCAN && hid != null) {
            Diagnostics.event("HID_SCAN_PERMISSION", hasScanPermission() ? "GRANTED" : "DENIED", -1);
            if (hasScanPermission()) scanBluetoothHosts();
            else setStatus("Bluetooth discovery permission denied.");
        }
    }

    private void pairAtIp(DeviceStore.Kind kind, String ip, String name) {
        if (kind == DeviceStore.Kind.GOOGLE_TV) {
            closeGoogleRemote();
            run("Requesting Google TV code…", () -> GoogleTvPairing.begin(wifi, ip, name), pairing -> {
                if (!activityStarted) { worker.execute(pairing::close); setStatus("Pairing cancelled. Reopen and retry."); return; }
                askGoogleCode(pairing);
            });
        } else {
            run("Wi-Fi / DIAL / TV TLS…", () -> FireTvBackend.inspect(wifi, ip),
                    fingerprint -> {
                        setStatus("Wi-Fi ready · " + wifi.lastAcquisitionMs() + " ms");
                        confirmCertificate(ip, fingerprint, name);
                    });
        }
    }

    private void askIp(DeviceStore.Kind kind, String name, boolean edit) {
        if (busy) return;

        // A watch IME can be awkward when a text field requires three dots.
        // Four numeric fields mean no separators, URI keyboard or autocorrect.
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(16), dp(2), dp(16), dp(4));
        form.addView(label("Enter the four IP numbers", 12, MUTED));
        EditText[] fields = new EditText[4];
        String[] preset = edit && device != null ? device.ip().split("\\.") : new String[]{"192", "168", "1", ""};
        LinearLayout pair = null;

        for (int i = 0; i < fields.length; i++) {
            if (i % 2 == 0) {
                pair = new LinearLayout(this);
                pair.setOrientation(LinearLayout.HORIZONTAL);
                pair.setGravity(Gravity.CENTER);
                form.addView(pair, new LinearLayout.LayoutParams(-1, -2));
            } else {
                pair.addView(label(".", 16, MUTED), new LinearLayout.LayoutParams(dp(10), -2));
            }
            EditText field = new EditText(this);
            field.setId(View.generateViewId());
            field.setSingleLine(true);
            field.setInputType(InputType.TYPE_CLASS_NUMBER);
            field.setImeOptions(i == 3 ? EditorInfo.IME_ACTION_DONE : EditorInfo.IME_ACTION_NEXT);
            field.setSelectAllOnFocus(true);
            field.setGravity(Gravity.CENTER);
            field.setTextSize(18);
            field.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(3)});
            field.setContentDescription("IP address number " + (i + 1));
            field.setHint(i == 3 ? "100" : "0");
            field.setText(preset[i]);
            fields[i] = field;
            pair.addView(field, new LinearLayout.LayoutParams(0, -2, 1));
        }
        for (int i = 0; i < 3; i++) fields[i].setNextFocusForwardId(fields[i + 1].getId());

        AlertDialog dialog = new AlertDialog.Builder(this).setTitle((kind == DeviceStore.Kind.FIRE_TV ? "Fire TV" : "Google TV") + " IPv4")
                .setView(form).setNegativeButton("Cancel", null)
                .setPositiveButton("Next", null).create();
        dialog.setOnShowListener(v -> {
            Button next = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            next.setOnClickListener(button -> {
                String ip = Protocol.privateIpv4FromOctets(
                        fields[0].getText().toString(), fields[1].getText().toString(),
                        fields[2].getText().toString(), fields[3].getText().toString());
                if (ip == null) {
                    fields[3].setError("Use four numbers, 0–255, on a private LAN.");
                    return;
                }
                dialog.dismiss();
                if (edit && device != null) {
                    DeviceStore.Device updated = device.withIp(ip);
                    run("Saving IP…", () -> store.update(updated), state -> applyRegistry(state, true));
                } else {
                    DeviceStore.Device previous = registry.at(kind, ip);
                    if (previous != null) selectDevice(previous);
                    else pairAtIp(kind, ip, name);
                }
            });
            fields[3].setOnEditorActionListener((view, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    next.performClick();
                    return true;
                }
                return false;
            });
            fields[3].requestFocus();
        });
        dialog.show();
    }

    private void confirmCertificate(String ip, String fingerprint, String name) {
        String formatted = fingerprint.replaceAll("(.{16})(?!$)", "$1\n");
        new AlertDialog.Builder(this).setTitle("Trust this Fire TV?")
                .setMessage(ip + "\nSHA-256:\n" + formatted
                        + "\n\nOnly continue if this is your TV on a trusted network. "
                        + "The first connection cannot authenticate its self-signed certificate. "
                        + "The watch will require this exact certificate after pairing.")
                .setNegativeButton("Cancel", (d, w) -> setStatus("Pairing cancelled."))
                .setPositiveButton("Request PIN", (d, w) -> run("Requesting TV PIN…", () -> {
                    FireTvBackend.requestPin(wifi, ip, fingerprint);
                    return true;
                }, ignored -> askPin(ip, fingerprint, name))).show();
    }

    private void askPin(String ip, String fingerprint, String name) {
        setStatus("Read PIN from your TV.");
        EditText pin = new EditText(this);
        pin.setSingleLine(true);
        pin.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        pin.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(4)});
        pin.setHint("0000");
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("TV PIN")
                .setView(pin).setNegativeButton("Cancel", null)
                .setPositiveButton("Pair", null).create();
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            String value = pin.getText().toString();
            if (!value.matches("[0-9]{4}")) { pin.setError("Four digits required"); return; }
            dialog.dismiss();
            run("Verifying PIN…", () -> {
                FireTvBackend.Device paired = FireTvBackend.verifyPin(wifi, ip, fingerprint, value);
                return store.save(DeviceStore.fireTv(paired, name));
            }, state -> applyRegistry(state, true));
        }));
        dialog.show();
    }

    private void askGoogleCode(GoogleTvPairing pairing) {
        pendingGooglePair = pairing;
        idleHandler.removeCallbacks(wifiIdleRelease);
        idleHandler.postDelayed(googlePairExpiry, 90_000L);
        setStatus("Read the six-character code from your TV.");
        EditText code = new EditText(this);
        code.setSingleLine(true);
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        code.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.AllCaps(),
                new android.text.InputFilter.LengthFilter(6)});
        code.setHint("A1B2C3");
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Google TV code")
                .setView(code).setNegativeButton("Cancel", null).setPositiveButton("Pair", null).create();
        googlePairDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (pendingGooglePair == pairing) cancelGooglePair("Pairing cancelled.");
        });
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            String value = code.getText().toString().trim();
            if (!value.matches("[0-9A-Fa-f]{6}")) { code.setError("Six hexadecimal characters required."); return; }
            pendingGooglePair = null;
            googlePairDialog = null;
            idleHandler.removeCallbacks(googlePairExpiry);
            dialog.dismiss();
            run("Verifying TV code…", () -> {
                try (GoogleTvPairing attempt = pairing) {
                    DeviceStore.Device paired = attempt.finish(value);
                    DeviceStore.State state = store.save(paired);
                    attempt.retain();
                    return state;
                }
            }, state -> applyRegistry(state, true));
        }));
        dialog.show();
        if (dialog.getWindow() != null) dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void cancelGooglePair(String message) {
        GoogleTvPairing old = pendingGooglePair;
        pendingGooglePair = null;
        AlertDialog dialog = googlePairDialog;
        googlePairDialog = null;
        idleHandler.removeCallbacks(googlePairExpiry);
        if (dialog != null) dialog.dismiss();
        if (old != null) {
            // KeyStore deletion and TLS close never run on the UI thread.
            worker.execute(old::close);
            setStatus(message);
            if (activityStarted) scheduleIdleRelease();
        }
    }

    private void activate(DeviceStore.Device paired) {
        closeGoogleRemote();
        device = paired;
        if (paired.kind() == DeviceStore.Kind.FIRE_TV) {
            backend = new FireTvBackend(wifi, paired.fireTv());
            keys = FireTvBackend.basicKeys();
        } else {
            backend = new GoogleTvBackend(wifi, paired);
            keys = GoogleTvBackend.basicKeys();
        }
        showRemote();
    }

    private static final class Check {
        final Set<RemoteKey> keys;
        final boolean capabilityRead;
        Check(Set<RemoteKey> keys, boolean capabilityRead) {
            this.keys = keys;
            this.capabilityRead = capabilityRead;
        }
    }
    private void checkConnection() {
        RemoteBackend target = backend;
        if (target == null) return;
        run("Checking connection…", () -> {
            target.ping();
            try { return new Check(target.capabilities(), true); }
            catch (Exception ignored) { return new Check(target instanceof GoogleTvBackend
                    ? GoogleTvBackend.basicKeys() : FireTvBackend.basicKeys(), false); }
        }, result -> {
            keys = result.keys;
            showRemote();
            setStatus(result.capabilityRead ? "Connected · " + device.ip() : "Connected · basic controls");
        });
    }

    private void send(RemoteKey key) {
        if (backend == null || !keys.contains(key)) return;
        RemoteBackend target = backend;
        run("Sending " + key.name() + "…", () -> {
            long start = Diagnostics.now();
            boolean ok = false;
            try {
                target.press(key);
                ok = true;
                return Diagnostics.now() - start;
            } finally {
                Diagnostics.command(bluetoothBackend(target), target instanceof GoogleTvBackend, key, ok, Diagnostics.now() - start);
            }
        }, elapsed -> setStatus((bluetoothBackend(target) ? "HID accepted · " : target instanceof GoogleTvBackend ? "Socket sent · " : "Sent · ") + elapsed + " ms"));
    }

    private void setBusy(boolean value) {
        busy = value;
        for (Button button : buttons) button.setEnabled(!value);
    }

    private <T> void run(String message, Callable<T> operation, Consumer<T> success) {
        if (busy) return;
        idleHandler.removeCallbacks(wifiIdleRelease);
        setBusy(true);
        setStatus(message);
        worker.execute(() -> {
            long started = Diagnostics.now();
            try {
                T result = operation.call();
                Diagnostics.event("OPERATION", "OK", Diagnostics.now() - started);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        if (result instanceof GoogleTvPairing orphan)
                            new Thread(orphan::close, "GoogleTV-pair-cleanup").start();
                        return;
                    }
                    setBusy(false);
                    success.accept(result);
                    scheduleIdleRelease();
                });
            } catch (Exception e) {
                Diagnostics.failure("OPERATION", e, started);
                // Deliberately do not log server responses, tokens, PINs or addresses.
                String error = e instanceof SSLHandshakeException
                        ? "TLS failed. Check certificate / IP."
                        : e instanceof java.net.SocketTimeoutException
                        ? "Timeout. Wake TV and check Wi-Fi."
                        : e instanceof java.net.ConnectException
                        ? "TV unreachable. Check IP / Wi-Fi."
                        : e instanceof java.io.IOException && e.getMessage() != null
                        && e.getMessage().length() < 100
                        ? e.getMessage() : "Operation failed. Retry or pair again.";
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    setBusy(false);
                    setStatus(error);
                    scheduleIdleRelease();
                });
            }
        });
    }

    private void scheduleIdleRelease() {
        idleHandler.removeCallbacks(wifiIdleRelease);
        if (!busy && !debugWifi && pendingGooglePair == null) idleHandler.postDelayed(wifiIdleRelease, WIFI_IDLE_MS);
    }

    @Override protected void onStart() {
        super.onStart();
        activityStarted = true;
        wifi.start();
        if (debugWifi) {
            if (Diagnostics.now() >= debugWifiUntil) setDebugWifi(false);
            else requestDebugWifi();
        }
        if (hid != null) hid.open();
        if (ble != null) ble.open();
    }

    @Override protected void onStop() {
        activityStarted = false;
        if (directLeTest != null) {
            directLeTest.close();
            directLeTest = null;
        }
        cancelGooglePair("Pairing cancelled · reopen and retry.");
        wifi.stop();
        closeGoogleRemote();
        endBleWakeWindow();
        cancelHostScan();
        idleHandler.removeCallbacks(wifiIdleRelease);
        if (hid != null) hid.suspend();
        if (ble != null) ble.suspend();
        super.onStop();
    }

    @Override protected void onDestroy() {
        cancelGooglePair("Pairing cancelled.");
        closeGoogleRemote();
        endBleWakeWindow();
        cancelHostScan();
        idleHandler.removeCallbacks(wifiIdleRelease);
        idleHandler.removeCallbacks(debugWifiExpiry);
        debugWifi = false;
        wifi.stop();
        endPairingWindow();
        if (hid != null) hid.close();
        hid = null;
        if (ble != null) ble.close();
        ble = null;
        worker.shutdown(); // in-flight discrete request may finish; no key is held.
        super.onDestroy();
    }
}
