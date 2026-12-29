package io.github.remotewatch;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothDevice;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import io.github.remotewatch.bluetooth.BleHidBackend;
import io.github.remotewatch.bluetooth.BleHidBackend.State;
import io.github.remotewatch.core.RemoteKey;
import io.github.remotewatch.ui.RemoteDial;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A separate, explicit Fire TV session. Never infer Bluetooth trust from a Wi-Fi selection. */
public final class FireBluetoothActivity extends Activity {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private BleHidBackend ble;
    private LinearLayout panel;
    private boolean options, sending, started;
    private volatile long generation;
    private State last;

    private boolean allowed() {
        return Build.VERSION.SDK_INT < 31 ||
                (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED);
    }

    private void requestAccess() {
        if (Build.VERSION.SDK_INT >= 31 && !allowed())
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_ADVERTISE}, 1);
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        ble = new BleHidBackend(this, () -> ui.post(this::refresh));
        if (saved == null) requestAccess();
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        if (allowed()) ble.open();
        render();
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        super.onRequestPermissionsResult(code, names, results);
        if (started && allowed()) ble.open();
        render();
    }

    @Override protected void onStop() {
        started = false;
        generation++;
        ble.suspend();
        super.onStop();
    }

    @Override protected void onDestroy() {
        ble.close();
        worker.shutdownNow();
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void refresh() {
        if (started && !isFinishing() && ble.state() != last) render();
    }

    private void button(int title, Runnable action) {
        Button item = new Button(this);
        item.setText(title);
        item.setAllCaps(false);
        item.setOnClickListener(v -> action.run());
        panel.addView(item, -1, -2);
    }

    private void render() {
        if (!started || isFinishing()) return;
        last = allowed() ? ble.state() : State.OFF;
        if (last != State.CONNECTED) options = false;
        if (last == State.CONNECTED && !options) {
            setContentView(new RemoteDial(this, ble.capabilities(), this::send, () -> {
                options = true;
                render();
            }));
            return;
        }
        ScrollView scroll = new ScrollView(this);
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int pad = getResources().getDisplayMetrics().widthPixels / 8;
        panel.setPadding(pad, pad, pad, pad);
        scroll.addView(panel);
        TextView status = new TextView(this);
        status.setGravity(Gravity.CENTER);
        status.setText(switch (last) {
            case OFF -> R.string.ui_enable_bluetooth_and_allow_nearby_device;
            case IDLE -> R.string.ui_bluetooth_visibility_stopped;
            case RECONNECT -> R.string.ui_reconnecting_to_fire_tv;
            case WAITING -> R.string.ui_on_fire_tv_search_for_a_game_controller;
            case PAIR -> R.string.ui_confirm_pairing_on_both_devices;
            case APPROVE, CONNECTED -> R.string.ui_fire_tv_bluetooth_beta;
            case SECURE -> R.string.ui_waiting_for_encryption;
            case SUBSCRIBE -> R.string.ui_waiting_for_hid_subscription;
            case PAUSED -> R.string.ui_paused;
        });
        panel.addView(status, -1, -2);
        if (last == State.APPROVE) button(R.string.ui_approve_this_fire_tv, this::confirm);
        if (last == State.CONNECTED) {
            button(R.string.ui_return_to_remote, () -> { options = false; render(); });
            button(R.string.ui_fire_tv_menu, () -> send(RemoteKey.MENU));
        } else button(R.string.ui_retry_bluetooth, () -> {
            if (!allowed()) requestAccess();
            else { ble.open(); ble.reconnectRemembered(); }
        });
        if (last != State.OFF) {
            button(R.string.ui_pair_another_fire_tv, () -> { ble.disconnect(); ble.pairAnother(); });
            if (ble.candidate() != null || last == State.RECONNECT) button(R.string.ui_forget, () -> { ble.forgetApproval(); ble.disconnect(); });
        }
        button(R.string.ui_return_to_wi_fi, this::finish);
        setContentView(scroll);
    }

    private void confirm() {
        BluetoothDevice target = ble.candidate();
        if (target == null || !allowed()) return;
        String address, name;
        try {
            address = target.getAddress();
            name = target.getName();
        } catch (SecurityException revoked) {
            failed();
            return;
        }
        new AlertDialog.Builder(this).setTitle(R.string.ui_approve_this_fire_tv)
                .setMessage((name == null ? "" : name) + " …" + address.substring(address.length() - 5))
                .setNegativeButton(R.string.ui_cancel, null)
                .setPositiveButton(android.R.string.ok, (d, i) -> {
                    try { ble.approve(target); }
                    catch (IOException | SecurityException error) { failed(); }
                }).show();
    }

    private void failed() {
        Toast.makeText(this, R.string.ui_retry_bluetooth, Toast.LENGTH_SHORT).show();
        render();
    }

    private void send(RemoteKey key) {
        if (sending || !started || !allowed()) return;
        sending = true;
        long epoch = generation;
        worker.execute(() -> {
            try { ble.press(key, () -> generation == epoch); }
            catch (Exception error) { ui.post(() -> { if (epoch == generation) failed(); }); }
            finally { ui.post(() -> sending = false); }
        });
    }
}
