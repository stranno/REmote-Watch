package io.github.remotewatch;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.util.Log;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** User-operated, bounded TV-side discovery probe. Does not change global Bluetooth settings. */
public final class BluetoothProbeActivity extends Activity {
    private static final String TAG = "REmoteProbe";
    private static final int CLASSIC = 1, LE = 2, BONDED = 3, PERMISSIONS = 81;
    private static final int MAX_RESULTS = 80;
    private final Handler timer = new Handler(Looper.getMainLooper());
    private final Map<String, String> known = new LinkedHashMap<>();
    private final Map<String, Button> rows = new LinkedHashMap<>();
    private final LeHidProbe probe = new LeHidProbe(this::say);
    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private ScanCallback leCallback;
    private LinearLayout results;
    private TextView status;
    private int mode, pending;
    private boolean registered;
    private final Runnable timeout = () -> stop("TIMEOUT");

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        BluetoothManager manager = getSystemService(BluetoothManager.class);
        adapter = manager == null ? null : manager.getAdapter();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(24 * getResources().getDisplayMetrics().density);
        root.setPadding(padding, padding, padding, padding);
        TextView heading = new TextView(this);
        heading.setText("REmote Bluetooth Probe");
        heading.setTextSize(24);
        root.addView(heading);
        LinearLayout controls = new LinearLayout(this);
        root.addView(controls);
        button(controls, "Classic scan", () -> request(CLASSIC));
        button(controls, "BLE scan", () -> request(LE));
        button(controls, "Bonded", () -> request(BONDED));
        button(controls, "Stop", () -> stop("USER_STOP"));
        status = new TextView(this);
        status.setText("Make the watch visible, then select Classic or BLE scan.");
        root.addView(status);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(false);
        scroll.setClipToPadding(true);
        results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        results.setClipChildren(true);
        scroll.addView(results, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        Log.i(TAG, "PROBE_START SDK=" + Build.VERSION.SDK_INT);
    }

    private void button(LinearLayout parent, String label, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        parent.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
        b.setOnClickListener(v -> action.run());
    }

    private String[] required() {
        return Build.VERSION.SDK_INT >= 31
                ? new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT}
                : new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    private void request(int next) {
        List<String> missing = new ArrayList<>();
        for (String p : required())
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        if (!missing.isEmpty()) {
            pending = next;
            requestPermissions(missing.toArray(new String[0]), PERMISSIONS);
        } else runScan(next);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code != PERMISSIONS) return;
        int next = pending;
        pending = 0;
        for (String p : required()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                say("PERMISSION_DENIED"); return;
            }
        }
        if (next != 0 && !isFinishing()) runScan(next);
    }

    private void say(String text) {
        status.setText(text);
        Log.i(TAG, text);
    }

    private void runScan(int next) {
        stop("RESTART");
        known.clear(); rows.clear(); results.removeAllViews();
        try {
            if (adapter == null || !adapter.isEnabled()) { say("BLUETOOTH_UNAVAILABLE_OR_OFF"); return; }
            if (next == BONDED) {
                for (BluetoothDevice d : adapter.getBondedDevices())
                    record("BONDED", d, d.getBluetoothClass(), null, null, null);
                say("BONDED_COUNT=" + known.size());
                return;
            }
            if (adapter.isDiscovering()) { say("SYSTEM_DISCOVERY_BUSY · Close TV pairing settings and retry."); return; }
            if (next == CLASSIC) {
                IntentFilter f = new IntentFilter(BluetoothDevice.ACTION_FOUND);
                f.addAction(BluetoothDevice.ACTION_NAME_CHANGED);
                f.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
                if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, f, Context.RECEIVER_EXPORTED);
                else registerReceiver(receiver, f);
                registered = true;
                if (!adapter.startDiscovery()) {
                    stop("CLASSIC_REJECTED"); return;
                }
                mode = CLASSIC;
                say("CLASSIC_SCAN_START");
                timer.postDelayed(timeout, 25_000);
            } else {
                scanner = adapter.getBluetoothLeScanner();
                if (scanner == null) { say("BLE_SCANNER_UNAVAILABLE"); return; }
                mode = LE;
                leCallback = new ScanCallback() {
                    @Override public void onScanResult(int callbackType, ScanResult result) {
                        runOnUiThread(() -> {
                            if (mode != LE || leCallback != this) return;
                            try {
                                ScanRecord r = result.getScanRecord();
                                record("BLE", result.getDevice(), null, r,
                                        result.getRssi(), result.isConnectable());
                            } catch (RuntimeException e) {
                                Log.i(TAG, "BLE_RESULT_ERROR " + e.getClass().getSimpleName());
                            }
                        });
                    }
                    @Override public void onScanFailed(int code) {
                        runOnUiThread(() -> { if (leCallback == this) stop("BLE_FAILED CODE=" + code); });
                    }
                };
                scanner.startScan(null, new ScanSettings.Builder()
                        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                        .setReportDelay(0).build(), leCallback);
                say("BLE_SCAN_START");
                timer.postDelayed(timeout, 25_000);
            }
        } catch (RuntimeException e) {
            stop("SCAN_ERROR " + e.getClass().getSimpleName());
        }
    }

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (mode != CLASSIC) return;
            try {
                if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(i.getAction())) {
                    if (!adapter.isDiscovering()) stop("CLASSIC_FINISHED");
                } else {
                    BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    if (d == null) return;
                    if (BluetoothDevice.ACTION_NAME_CHANGED.equals(i.getAction()) &&
                            !known.containsKey(d.getAddress())) return;
                    BluetoothClass clazz = i.getParcelableExtra(BluetoothDevice.EXTRA_CLASS);
                    record("CLASSIC", d, clazz == null ? d.getBluetoothClass() : clazz, null, null, null);
                }
            } catch (RuntimeException e) {
                Log.i(TAG, "CLASSIC_RESULT_ERROR " + e.getClass().getSimpleName());
            }
        }
    };

    private static String cleanName(String name) {
        if (name == null || name.trim().isEmpty()) return "(unnamed)";
        String clean = name.replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").trim();
        return clean.length() > 80 ? clean.substring(0, 80) : clean;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /** Parse GAP Appearance (AD type 0x19) from raw TLV advertising data. */
    private static String appearance(ScanRecord record) {
        if (record == null) return "n/a";
        byte[] raw = record.getBytes();
        if (raw == null) return "absent";
        for (int i = 0; i < raw.length;) {
            int length = raw[i++] & 0xff;
            if (length == 0 || length > raw.length - i) break;
            if ((raw[i] & 0xff) == 0x19 && length == 3)
                return String.format("0x%04X", (raw[i + 1] & 0xff) | ((raw[i + 2] & 0xff) << 8));
            i += length;
        }
        return "absent";
    }

    static String suffix(BluetoothDevice d) {
        String a = d.getAddress();
        return a.length() >= 5 ? a.substring(a.length() - 5) : "?";
    }

    private void record(String source, BluetoothDevice d, BluetoothClass clazz, ScanRecord r,
                        Integer rssi, Boolean connectable) {
        String key = d.getAddress();
        if (!known.containsKey(key) && known.size() >= MAX_RESULTS) return;
        String name = r == null ? null : r.getDeviceName();
        if (name == null) name = d.getName();
        List<ParcelUuid> advertised = r == null ? null : r.getServiceUuids();
        boolean hid = advertised != null && advertised.contains(ParcelUuid.fromString(
                "00001812-0000-1000-8000-00805f9b34fb"));
        String details = source + " NAME=" + cleanName(name) + " ID=…:" + suffix(d)
                + " TYPE=" + d.getType() + " BOND=" + d.getBondState()
                + " MAJOR=" + (clazz == null ? "?" : String.format("0x%04X", clazz.getMajorDeviceClass()))
                + " CLASS=" + (clazz == null ? "?" : String.format("0x%04X", clazz.getDeviceClass()))
                + " ADV_HID=" + (r == null ? "n/a" : hid)
                + " ADV_FLAGS=" + (r == null ? "n/a" : r.getAdvertiseFlags())
                + " APPEARANCE=" + appearance(r)
                + " CONNECTABLE=" + (connectable == null ? "?" : connectable)
                + " ADV_UUIDS=" + (advertised == null ? "[]" : advertised)
                + " CACHED_UUIDS=" + Arrays.toString(d.getUuids());
        if (details.equals(known.get(key))) return; // suppress repeated advertisements and RSSI churn
        known.put(key, details);
        Log.i(TAG, details + (rssi == null ? "" : " RSSI=" + rssi));
        Button row = rows.get(key);
        if (row == null) {
            row = new Button(this);
            row.setAllCaps(false);
            row.setSingleLine(true);
            row.setEllipsize(TextUtils.TruncateAt.END);
            row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            row.setTextSize(15);

            // Fixed-height, single-line rows: Fire OS's widget theme may not
            // measure long wrapping UUID strings correctly on low-resolution TVs.
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(58));
            lp.bottomMargin = dp(4);
            results.addView(row, hid ? 0 : results.getChildCount(), lp);
            rows.put(key, row);
        }
        row.setOnClickListener(v -> pairDialog(d, hid && Boolean.TRUE.equals(connectable)));
        // Keep detailed class, UUIDs and flags in logcat, not in scrollable buttons.
        row.setText(cleanName(name) + " · …:" + suffix(d) + " · " + source
                + (hid ? " · HID" : "") + (d.getBondState() == BluetoothDevice.BOND_BONDED ? " · Paired" : ""));
    }

    private void pairDialog(BluetoothDevice device, boolean leHid) {
        try {
            if (leHid) {
                AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("Try HID over LE?")
                        .setMessage(cleanName(device.getName()) + " · …:" + suffix(device)
                                + "\nLE test reads the watch’s encrypted PnP ID. Android may ask to pair."
                                + " Only proceed for your watch.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("LE test", (d, w) -> {
                            stop("LE_TEST");
                            probe.start(this, device);
                        });
                if (device.getBondState() == BluetoothDevice.BOND_NONE)
                    dialog.setNeutralButton("Pair as before", (d, w) -> pairDialog(device, false));
                dialog.show();
                return;
            }
            if (device.getBondState() != BluetoothDevice.BOND_NONE) {
                say("DEVICE_ALREADY_BONDED_OR_BONDING ID=…:" + suffix(device));
                return;
            }
            new AlertDialog.Builder(this).setTitle("Pair this device from the TV?")
                    .setMessage(cleanName(device.getName()) + " · …:" + suffix(device)
                            + "\nAndroid will handle pairing. No profile is forced.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Pair", (dialog, which) -> {
                        stop("PAIRING_REQUEST");
                        try { say("CREATE_BOND ACCEPTED=" + device.createBond() + " ID=…:" + suffix(device)); }
                        catch (RuntimeException e) { say("PAIR_ERROR " + e.getClass().getSimpleName()); }
                    }).show();
        } catch (RuntimeException e) { say("PAIR_UNAVAILABLE"); }
    }

    private void stop(String reason) {
        probe.close();
        int previous = mode;
        mode = 0;
        timer.removeCallbacks(timeout);
        ScanCallback callback = leCallback; leCallback = null;
        if (scanner != null && callback != null) {
            try { scanner.stopScan(callback); } catch (RuntimeException ignored) {}
        }
        scanner = null;
        if (registered) {
            try { unregisterReceiver(receiver); } catch (RuntimeException ignored) {}
            registered = false;
        }
        if (previous == CLASSIC && adapter != null) {
            try { if (adapter.isDiscovering()) adapter.cancelDiscovery(); } catch (RuntimeException ignored) {}
        }
        say(reason + " COUNT=" + known.size());
    }

    // Observe actual OS input without consuming it or recording typed characters.
    @Override public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        android.view.InputDevice input = event.getDevice();
        if (input != null && !input.isVirtual() && event.getAction() == android.view.KeyEvent.ACTION_DOWN
                && event.getRepeatCount() == 0 && event.getKeyCode() >= android.view.KeyEvent.KEYCODE_DPAD_UP
                && event.getKeyCode() <= android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            Log.i(TAG, "DPAD_INPUT DEVICE=" + input.getId() + " SOURCE=" + event.getSource());
        return super.dispatchKeyEvent(event);
    }

    @Override public boolean dispatchGenericMotionEvent(android.view.MotionEvent event) {
        if (event.isFromSource(android.view.InputDevice.SOURCE_JOYSTICK)
                && (event.getAxisValue(android.view.MotionEvent.AXIS_HAT_X) != 0
                || event.getAxisValue(android.view.MotionEvent.AXIS_HAT_Y) != 0))
            Log.i(TAG, "HAT_INPUT DEVICE=" + event.getDeviceId());
        return super.dispatchGenericMotionEvent(event);
    }

    @Override protected void onStop() {
        stop("PROBE_STOP");
        super.onStop();
    }
}
