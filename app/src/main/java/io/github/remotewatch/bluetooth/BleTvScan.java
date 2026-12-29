package io.github.remotewatch.bluetooth;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.os.Handler;
import android.os.Looper;
import io.github.remotewatch.core.Diagnostics;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.BiConsumer;

/** Single-use foreground inquiry. A scan result says nothing about HID host support. */
public final class BleTvScan extends ScanCallback {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinkedHashMap<BluetoothDevice, ScanResult> seen = new LinkedHashMap<>();
    private final BiConsumer<List<ScanResult>, String> done;
    private BluetoothLeScanner scanner;

    public BleTvScan(BiConsumer<List<ScanResult>, String> done) { this.done = done; }

    public void start(BluetoothAdapter adapter) {
        try {
            scanner = adapter == null ? null : adapter.getBluetoothLeScanner();
            if (scanner == null) { done.accept(java.util.Collections.emptyList(), "BLE scanner unavailable"); return; }
            scanner.startScan(null, new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), this);
            main.postDelayed(() -> finish(null), 12_000);
            Diagnostics.event("BLE_TV_SCAN", "START", -1);
        } catch (RuntimeException e) {
            cancel();
            done.accept(java.util.Collections.emptyList(), "BLE scan unavailable · check permissions");
        }
    }

    @Override public void onScanResult(int type, ScanResult result) {
        main.post(() -> {
            if (scanner == null || result == null || result.getDevice() == null) return;
            BluetoothDevice device = result.getDevice();
            ScanResult old = seen.get(device);
            if (old == null && seen.size() >= 128) return;
            if (old == null || (!old.isConnectable() && result.isConnectable())
                    || (old.isConnectable() == result.isConnectable()
                        && advertisedName(old) == null && advertisedName(result) != null))
                seen.put(device, result);
        });
    }

    public static String advertisedName(ScanResult result) {
        ScanRecord record = result.getScanRecord();
        return record == null ? null : record.getDeviceName();
    }

    @Override public void onScanFailed(int code) {
        main.post(() -> finish("BLE scan failed · " + code));
    }

    private void finish(String error) {
        if (scanner == null) return;
        List<ScanResult> results = new ArrayList<>(seen.values());
        cancel();
        done.accept(results, error);
    }

    public void cancel() {
        BluetoothLeScanner active = scanner;
        scanner = null;
        main.removeCallbacksAndMessages(null);
        seen.clear();
        if (active != null) {
            try { active.stopScan(this); } catch (RuntimeException ignored) {}
        }
    }
}
