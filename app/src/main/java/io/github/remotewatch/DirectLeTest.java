package io.github.remotewatch;

import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.widget.EditText;
import io.github.remotewatch.core.Diagnostics;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** One foreground LE attempt, isolated from HID advertising and host approvals. */
final class DirectLeTest extends BluetoothGattCallback {
    private final Activity activity;
    private final BluetoothManager manager;
    private final Handler main = new Handler(Looper.getMainLooper());
    private AlertDialog dialog;
    private BluetoothGatt client;

    DirectLeTest(Activity activity) {
        this.activity = activity;
        manager = activity.getSystemService(BluetoothManager.class);
    }

    void show() {
        try {
            BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
            if (adapter == null || !adapter.isEnabled()) { result("Bluetooth off"); return; }
            List<BluetoothDevice> devices = new ArrayList<>(adapter.getBondedDevices());
            String[] labels = new String[devices.size() + 1];
            for (int i = 0; i < devices.size(); i++) {
                BluetoothDevice d = devices.get(i);
                String name = d.getName();
                labels[i] = (name == null ? "Paired" : name) + " · …" + suffix(d);
            }
            labels[devices.size()] = "Enter public BT address";
            dialog = new AlertDialog.Builder(activity).setTitle("Direct LE test")
                    .setItems(labels, (ignored, i) -> {
                        if (i == devices.size()) manual(adapter);
                        else confirm(devices.get(i));
                    }).setNegativeButton("Cancel", null).show();
        } catch (RuntimeException e) { result("Bluetooth unavailable"); }
    }

    private static String suffix(BluetoothDevice d) {
        return d.getAddress().substring(12);
    }

    private void manual(BluetoothAdapter adapter) {
        EditText field = new EditText(activity);
        field.setSingleLine();
        field.setHint("12 hex digits");
        dialog = new AlertDialog.Builder(activity).setTitle("TV Bluetooth MAC")
                .setView(field).setNegativeButton("Cancel", null)
                .setPositiveButton("Next", (ignored, i) -> {
                    String hex = field.getText().toString().trim().replace(":", "")
                            .replace("-", "").toUpperCase(Locale.ROOT);
                    if (!hex.matches("[0-9A-F]{12}")) { result("Invalid address"); return; }
                    String address = hex.replaceAll("(..)(?!$)", "$1:");
                    try { confirm(adapter.getRemoteDevice(address)); }
                    catch (RuntimeException e) { result("Address unavailable"); }
                }).show();
    }

    private void confirm(BluetoothDevice d) {
        dialog = new AlertDialog.Builder(activity).setTitle("Test your TV?")
                .setMessage(d.getAddress() + "\nLE only · no pairing")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Test", (ignored, i) -> start(d)).show();
    }

    private void start(BluetoothDevice d) {
        try {
            if (manager.getConnectedDevices(BluetoothProfile.GATT).contains(d)
                    || manager.getConnectedDevices(BluetoothProfile.GATT_SERVER).contains(d)) {
                result("Already connected · inconclusive");
                return;
            }
            dialog = new AlertDialog.Builder(activity).setTitle("Direct LE · 30 s")
                    .setMessage("Connecting to …" + suffix(d))
                    .setNegativeButton("Cancel", (ignored, i) -> close())
                    .setOnCancelListener(ignored -> close()).show();
            dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            Diagnostics.event("BLE_DIRECT", "START PEER=" + suffix(d) + " BOND=" + d.getBondState(), -1);
            client = d.connectGatt(activity.getApplicationContext(), false, this, BluetoothDevice.TRANSPORT_LE);
            if (client == null) { result("LE request rejected"); return; }
            main.postDelayed(() -> result("LE timeout"), 30_000);
        } catch (RuntimeException e) { result("LE error " + e.getClass().getSimpleName()); }
    }

    @Override public void onConnectionStateChange(BluetoothGatt gatt, int status, int state) {
        main.post(() -> {
            if (client != gatt) return;
            if (status == BluetoothGatt.GATT_SUCCESS && state == BluetoothProfile.STATE_CONNECTED)
                result("LE connected · HID untested");
            else if (status != BluetoothGatt.GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED)
                result("LE closed · status " + status);
        });
    }

    private void result(String text) {
        close();
        Diagnostics.event("BLE_DIRECT", text, -1);
        if (!activity.isFinishing() && !activity.isDestroyed())
            dialog = new AlertDialog.Builder(activity).setTitle("Direct LE test")
                    .setMessage(text).setPositiveButton("OK", null).show();
    }

    void close() {
        main.removeCallbacksAndMessages(null);
        BluetoothGatt old = client;
        client = null;
        if (old != null) {
            try { old.close(); } catch (RuntimeException ignored) {}
        }
        if (dialog != null) dialog.dismiss();
        dialog = null;
    }
}
