package io.github.remotewatch;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelUuid;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import io.github.remotewatch.bluetooth.BluetoothHostDiscovery;
import io.github.remotewatch.core.Diagnostics;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Test native audio-first bonding independently of our HID registration.
 * Uses the system's actual A2DP source role; does not emulate an audio sink,
 * alter the global device class, route audio or connect protected profiles.
 */
public final class AudioPairActivity extends Activity {
    private static final int CONNECT = 41, SCAN = 42, VISIBLE = 43, VISIBLE_RESULT = 44;
    private BluetoothAdapter adapter;
    private BluetoothA2dp a2dp;
    private BluetoothDevice selected;
    private BluetoothHostDiscovery discovery;
    private boolean started, observing;
    private int generation;
    private TextView status;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        BluetoothManager manager = getSystemService(BluetoothManager.class);
        adapter = manager == null ? null : manager.getAdapter();
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setPadding(dp(20), dp(20), dp(20), dp(24));
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        body.setBackgroundColor(Color.rgb(16, 18, 22));
        scroll.addView(body);
        TextView title = text("Audio-first test", 15);
        title.setTextColor(Color.rgb(120,216,197));
        body.addView(title);
        body.addView(text("Native Bluetooth first. HID is OFF. Select only your TV. No audio is played by this app.", 12));
        status = text("Enable Nearby devices to inspect the link.", 12);
        body.addView(status);
        button(body, "Native Bluetooth settings", () -> {
            try { startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); }
            catch (RuntimeException e) { message("Open Bluetooth settings manually."); }
        });
        button(body, "Make watch visible · 120 s", this::makeVisible);
        button(body, "Scan hosts & pair", this::scan);
        button(body, "Choose paired TV", this::choosePaired);
        button(body, "Refresh audio / bond", this::snapshot);
        button(body, "Read TV service UUIDs", this::readServices);
        button(body, "Try Media remote HID", () -> handoff("media"));
        button(body, "Try Standard HID", () -> handoff("standard"));
        button(body, "Try BLE HID", () -> handoff("ble"));
        button(body, "DBG", () -> new AlertDialog.Builder(this).setTitle("Audio-first DBG")
                .setMessage(Diagnostics.snapshot()).setPositiveButton("Close", null).show());
        button(body, "Back", this::finish);
        setContentView(scroll);
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private TextView text(String value, int size) {
        TextView v = new TextView(this);
        v.setText(value); v.setTextSize(size); v.setTextColor(Color.WHITE);
        v.setGravity(Gravity.CENTER); v.setPadding(0, dp(5), 0, dp(5));
        return v;
    }
    private void button(LinearLayout parent, String label, Runnable action) {
        Button b = new Button(this); b.setText(label); b.setAllCaps(false); b.setTextSize(12);
        b.setOnClickListener(v -> action.run());
        parent.addView(b, new LinearLayout.LayoutParams(-1, -2));
    }
    private void message(String text) { status.setText(text); }

    private boolean allowed(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }
    private boolean connectAllowed() {
        return Build.VERSION.SDK_INT < 31 || allowed(Manifest.permission.BLUETOOTH_CONNECT);
    }
    private boolean ready() {
        if (!connectAllowed()) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, CONNECT);
            return false;
        }
        if (adapter == null || !adapter.isEnabled()) { message("Enable Bluetooth in Settings."); return false; }
        attach();
        return true;
    }

    @Override protected void onStart() {
        super.onStart(); started = true;
        Diagnostics.event("AUDIO_TRIAL", "FOREGROUND_HID_OFF", -1);
        if (connectAllowed()) {
            attach();
            snapshot();
        }
    }

    @Override protected void onStop() {
        started = false;
        if (discovery != null) { discovery.cancel(); discovery = null; }
        detach();
        super.onStop();
    }

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            try {
                String action = i.getAction();
                BluetoothDevice peer = device(i);
                boolean target = selected != null && selected.equals(peer);
                // Before selection, log only anonymous bond events, not unrelated ACL traffic.
                if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(action)) {
                    Diagnostics.event("AUDIO_TRIAL", "BOND TARGET=" + target + " STATE="
                            + i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1), -1);
                    if (target) snapshot();
                } else if (target && BluetoothDevice.ACTION_UUID.equals(action)) {
                    Diagnostics.event("AUDIO_TRIAL", "SDP_CALLBACK", -1);
                    snapshot();
                } else if (target && BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(action)) {
                    Diagnostics.event("AUDIO_TRIAL", "A2DP_STATE=" +
                            i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1), -1);
                    snapshot();
                } else if (target && (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)
                        || BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action))) {
                    Diagnostics.event("AUDIO_TRIAL", BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)
                            ? "ACL_CONNECTED" : "ACL_DISCONNECTED", -1);
                    snapshot();
                }
            } catch (RuntimeException e) { Diagnostics.event("AUDIO_TRIAL", "EVENT_UNAVAILABLE", -1); }
        }
    };
    @SuppressWarnings("deprecation")
    private static BluetoothDevice device(Intent i) {
        return Build.VERSION.SDK_INT >= 33 ? i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class)
                : i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
    }

    private void attach() {
        if (!started || observing || adapter == null || !connectAllowed()) return;
        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        filter.addAction(BluetoothDevice.ACTION_UUID);
        filter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        filter.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        try {
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            else registerReceiver(receiver, filter);
            observing = true;
            final int epoch = ++generation;
            boolean requested = adapter.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
                @Override public void onServiceConnected(int id, BluetoothProfile p) {
                    if (!(p instanceof BluetoothA2dp)) return;
                    if (!started || epoch != generation) {
                        adapter.closeProfileProxy(id, p);
                        return;
                    }
                    a2dp = (BluetoothA2dp)p;
                    Diagnostics.event("AUDIO_TRIAL", "A2DP_SOURCE_PROXY_READY", -1);
                    snapshot();
                }
                @Override public void onServiceDisconnected(int id) {
                    if (epoch != generation) return;
                    a2dp = null;
                    Diagnostics.event("AUDIO_TRIAL", "A2DP_SOURCE_PROXY_LOST", -1);
                }
            }, BluetoothProfile.A2DP);
            Diagnostics.event("AUDIO_TRIAL", "A2DP_PROXY_REQUEST=" + requested, -1);
        } catch (RuntimeException e) {
            detach();
            Diagnostics.event("AUDIO_TRIAL", "OBSERVE_FAILED", -1);
        }
    }

    private void detach() {
        generation++;
        if (observing) {
            try { unregisterReceiver(receiver); } catch (RuntimeException ignored) {}
            observing = false;
        }
        if (a2dp != null) {
            try { adapter.closeProfileProxy(BluetoothProfile.A2DP, a2dp); } catch (RuntimeException ignored) {}
            a2dp = null;
        }
    }

    private void makeVisible() {
        if (!ready()) return;
        if (Build.VERSION.SDK_INT >= 31 && !allowed(Manifest.permission.BLUETOOTH_ADVERTISE)) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_ADVERTISE}, VISIBLE); return;
        }
        try {
            Intent i = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
            i.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120);
            Diagnostics.event("AUDIO_TRIAL", "NATIVE_VISIBILITY_REQUEST", -1);
            startActivityForResult(i, VISIBLE_RESULT);
        } catch (RuntimeException e) { message("Visibility unavailable. Try native settings."); }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == VISIBLE_RESULT) {
            Diagnostics.event("AUDIO_TRIAL", "NATIVE_VISIBILITY_RESULT=" + resultCode, -1);
            message(resultCode > 0 ? "Visible. Search for the watch on the TV." : "Visibility not confirmed.");
        }
    }

    private void scan() {
        if (!ready() || discovery != null) return;
        String p = Build.VERSION.SDK_INT >= 31 ? Manifest.permission.BLUETOOTH_SCAN : Manifest.permission.ACCESS_FINE_LOCATION;
        if (!allowed(p)) { requestPermissions(new String[]{p}, SCAN); return; }
        discovery = new BluetoothHostDiscovery(this);
        message("Scanning hosts…");
        try {
            discovery.start(hosts -> {
                discovery = null;
                if (!started || isFinishing()) return;
                if (hosts.isEmpty()) { message("No hosts. Try TV search / native settings."); return; }
                String[] labels = new String[hosts.size()];
                for (int i=0;i<hosts.size();i++) labels[i] = hosts.get(i).label();
                new AlertDialog.Builder(this).setTitle("Select your TV only")
                        .setItems(labels, (d,i) -> select(hosts.get(i).device, true))
                        .setNegativeButton("Cancel", null).show();
            });
        } catch (Exception e) { discovery = null; message("Scan unavailable. Use native pairing."); }
    }

    private void choosePaired() {
        if (!ready()) return;
        try {
            List<BluetoothDevice> devices = new ArrayList<>(adapter.getBondedDevices());
            devices.sort(Comparator.comparing(this::name));
            if (devices.isEmpty()) { message("No paired devices. Pair in system settings first."); return; }
            String[] labels = new String[devices.size()];
            for (int i=0;i<devices.size();i++) labels[i]=name(devices.get(i))+" · "+devices.get(i).getAddress();
            new AlertDialog.Builder(this).setTitle("Choose the paired TV")
                    .setItems(labels,(d,i)->select(devices.get(i),false)).setNegativeButton("Cancel",null).show();
        } catch (RuntimeException e) { message("Cannot read paired devices."); }
    }
    private String name(BluetoothDevice b) {
        try { String n=b.getName(); return n==null ? "Bluetooth device" : n; }
        catch (RuntimeException e) { return "Bluetooth device"; }
    }
    private void select(BluetoothDevice b, boolean offerBond) {
        selected=b; snapshot();
        try {
            if (offerBond && b.getBondState()!=BluetoothDevice.BOND_BONDED) {
                new AlertDialog.Builder(this).setTitle("Native pairing")
                        .setMessage("Pair with "+name(b)+"? Confirm matching codes on both devices.")
                        .setNegativeButton("Cancel",null).setPositiveButton("Pair",(d,w)->{
                            try {
                                boolean accepted=b.createBond();
                                Diagnostics.event("AUDIO_TRIAL","NATIVE_CREATE_BOND="+accepted,-1);
                                message(accepted?"Confirm pairing on both devices.":"Bond request rejected.");
                            } catch (RuntimeException e) { message("Pairing unavailable."); }
                        }).show();
            }
        } catch (RuntimeException e) { message("Pairing unavailable."); }
    }

    private static boolean has(ParcelUuid[] uuids, String shortId) {
        if (uuids == null) return false;
        ParcelUuid wanted=ParcelUuid.fromString("0000"+shortId+"-0000-1000-8000-00805f9b34fb");
        for (ParcelUuid u:uuids) if (wanted.equals(u)) return true;
        return false;
    }

    private void snapshot() {
        if (!started || !connectAllowed()) return;
        if (adapter == null || !adapter.isEnabled()) { message("Bluetooth disabled or unavailable."); return; }
        try {
            if (selected==null) {
                message("Pair natively, then Choose paired TV. A2DP source: "+(a2dp==null?"not ready":"ready"));
                return;
            }
            ParcelUuid[] u=selected.getUuids();
            BluetoothClass clazz=selected.getBluetoothClass();
            int state=a2dp==null?-1:a2dp.getConnectionState(selected);
            int bond=selected.getBondState();
            boolean sink=has(u,"110b"), source=has(u,"110a"), target=has(u,"110c"),
                    controller=has(u,"110f"), genericAvrcp=has(u,"110e"), hid=has(u,"1124");
            Diagnostics.event("AUDIO_TRIAL","SNAP BOND="+bond+" CLASS="+(clazz==null?-1:clazz.getDeviceClass())
                    +" TYPE="+selected.getType()+" A2DP_SOURCE_STATE="+state+" UUID_COUNT="+(u==null?-1:u.length)
                    +" PEER_SINK="+sink+" PEER_SOURCE="+source+" AVRCP_TARGET="+target
                    +" AVRCP_CONTROLLER="+controller+" AVRCP_GENERIC="+genericAvrcp+" HID="+hid,-1);
            message(name(selected)+"\nBond: "+(bond==BluetoothDevice.BOND_BONDED?"paired":bond==BluetoothDevice.BOND_BONDING?"pairing":"none")
                    +"\nNative audio: "+(state==BluetoothProfile.STATE_CONNECTED?"connected":state==BluetoothProfile.STATE_CONNECTING?"connecting":state<0?"unknown":"not connected")
                    +"\nCached TV: "+(sink?"A2DP sink ":"")+(source?"A2DP source ":"")+(target?"AVRCP target ":"")+(controller?"AVRCP controller ":"")+(genericAvrcp?"AVRCP ":"")+(hid?"HID ":"")
                    +"\nAbsent UUIDs are inconclusive.");
        } catch (RuntimeException e) { message("Audio / bond state unavailable."); }
    }

    private void readServices() {
        if (!ready() || selected==null) { message("Choose paired TV first."); return; }
        try {
            boolean ok=selected.fetchUuidsWithSdp();
            Diagnostics.event("AUDIO_TRIAL","SDP_REQUEST="+ok,-1);
            message(ok?"Waiting for SDP / cached services…":"SDP request rejected.");
        } catch (RuntimeException e) { message("SDP unavailable."); }
    }

    private void handoff(String transport) {
        try {
            if (selected==null || selected.getBondState()!=BluetoothDevice.BOND_BONDED) {
                message("Choose a natively paired TV first."); return;
            }
            snapshot();
            Diagnostics.event("AUDIO_TRIAL","HANDOFF_"+transport.toUpperCase(java.util.Locale.ROOT),-1);
            // Do not connect on its behalf; select/approve the same peer in the HID UI.
            setResult(RESULT_OK,new Intent().putExtra("trial",transport));
            finish();
        } catch (RuntimeException e) { message("Check the native TV bond."); }
    }

    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] grants) {
        super.onRequestPermissionsResult(code,permissions,grants);
        if (grants.length==0 || grants[0]!=PackageManager.PERMISSION_GRANTED) { message("Permission denied."); return; }
        if (code==CONNECT) { attach(); snapshot(); }
        else if (code==SCAN) scan();
        else if (code==VISIBLE) makeVisible();
    }
}
