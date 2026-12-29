package io.github.remotewatch;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import io.github.remotewatch.core.BleHidProtocol;
import java.util.Arrays;
import java.util.function.Consumer;

/** TV only. Leave HID report access and the CCC entirely to Android's HID host. */
final class LeHidProbe extends BluetoothGattCallback {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Consumer<String> status;
    private BluetoothGatt client;
    private final Runnable timeout = () -> finish("LE_TIMEOUT");

    LeHidProbe(Consumer<String> status) { this.status = status; }

    void start(Context context, BluetoothDevice device) {
        close();
        try {
            client = device.connectGatt(context, false, this, BluetoothDevice.TRANSPORT_LE);
            if (client == null) { finish("LE_OPEN_FAILED"); return; }
            status.accept("LE_CONNECTING · …:" + BluetoothProbeActivity.suffix(device));
            main.postDelayed(timeout, 60_000);
        } catch (RuntimeException e) { fail(e); }
    }

    void close() {
        main.removeCallbacksAndMessages(null);
        BluetoothGatt old = client;
        client = null;
        // Release just this GATT client. Never disconnect the system's HID client.
        if (old != null) {
            try { old.close(); } catch (RuntimeException ignored) {}
        }
    }

    private void finish(String message) {
        close();
        status.accept(message);
    }

    private void fail(RuntimeException e) { finish("LE_ERROR " + e.getClass().getSimpleName()); }

    private void handle(BluetoothGatt gatt, Runnable action) {
        main.post(() -> {
            if (gatt != client) return;
            try { action.run(); } catch (RuntimeException e) { fail(e); }
        });
    }

    @Override public void onConnectionStateChange(BluetoothGatt gatt, int result, int state) {
        handle(gatt, () -> {
            if (result != BluetoothGatt.GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED) {
                finish("LE_LINK_CLOSED STATUS=" + result);
            } else if (state == BluetoothProfile.STATE_CONNECTED) {
                status.accept("LE_DISCOVERING BOND=" + gatt.getDevice().getBondState());
                if (!gatt.discoverServices()) finish("LE_DISCOVERY_REJECTED");
            }
        });
    }

    @Override public void onServicesDiscovered(BluetoothGatt gatt, int result) {
        handle(gatt, () -> {
            if (result != BluetoothGatt.GATT_SUCCESS) { finish("LE_DISCOVERY_STATUS=" + result); return; }
            boolean hid = gatt.getService(BleHidProtocol.HID_SERVICE) != null;
            BluetoothGattService info = gatt.getService(BleHidProtocol.DEVICE_INFO_SERVICE);
            BluetoothGattCharacteristic pnp = info == null ? null : info.getCharacteristic(BleHidProtocol.PNP_ID);
            if (!hid || pnp == null) {
                finish("LE_SERVICES HID=" + hid + " PNP=" + (pnp != null) + " · Check watch BLE mode");
                return;
            }
            // This watch requires encryption for PnP ID. Android may initiate SMP on
            // this LE link or resume encryption with an existing key.
            status.accept("LE_HID_FOUND · Confirm pairing if prompted");
            if (!gatt.readCharacteristic(pnp)) finish("LE_PNP_READ_REJECTED");
        });
    }

    @SuppressWarnings("deprecation")
    @Override public void onCharacteristicRead(BluetoothGatt gatt, BluetoothGattCharacteristic c, int result) {
        onCharacteristicRead(gatt, c, c.getValue(), result);
    }

    @Override public void onCharacteristicRead(BluetoothGatt gatt, BluetoothGattCharacteristic c,
                                               byte[] value, int result) {
        boolean matches = Arrays.equals(value, BleHidProtocol.pnpId());
        handle(gatt, () -> {
            if (!BleHidProtocol.PNP_ID.equals(c.getUuid())) return;
            if (result != BluetoothGatt.GATT_SUCCESS || !matches) {
                finish("LE_PNP STATUS=" + result + " MATCH=" + matches + " BOND=" + gatt.getDevice().getBondState());
                return;
            }
            status.accept("LE_PNP_OK BOND=" + gatt.getDevice().getBondState()
                    + " · Approve on watch and test D-pad");
            main.removeCallbacks(timeout);
            main.postDelayed(() -> {
                if (gatt == client) finish("LE_PROBE_RELEASED · Test D-pad again");
            }, 15_000);
        });
    }
}
