package io.github.remotewatch;

import android.app.Activity;
import android.Manifest;
import android.content.Intent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.os.PowerManager;
import android.content.pm.PackageManager;
import android.os.Build;
import io.github.remotewatch.core.Diagnostics;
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
import java.util.HashSet;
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
    private static final long WIFI_IDLE_MS = 15_000L;
    private static final long DEBUG_WIFI_MS = 10 * 60_000L;
    private boolean debugWifi;
    private long debugWifiUntil;
    private final Runnable wifiIdleRelease = () -> {
        if (this.activityStarted && this.interactive && !busy && !debugWifi && wifi != null && this.pendingGooglePair == null) {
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
    private DeviceStore.Device device;
    private DeviceStore.State registry = new DeviceStore.State(java.util.Collections.emptyList(), null);
    private GoogleTvPairing pendingGooglePair;
    private AlertDialog googlePairDialog;
    private final Runnable googlePairExpiry = () -> cancelGooglePair("Pairing expired. Request a new code.");
    private boolean activityStarted, interactive;
    private volatile long visibilityEpoch;
    private static final int REQUEST_NOTIFICATIONS = 26;
    private final Set<String> capabilityAttempted = new HashSet<>();
    private final BroadcastReceiver screenState = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) updateInteractive(false);
            else if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) updateInteractive(isScreenInteractive());
        }
    };
    private Set<RemoteKey> keys = FireTvBackend.basicKeys();

    @Override public void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        Diagnostics.enable(getPreferences(MODE_PRIVATE).getBoolean("dbg", true));
        Diagnostics.event("APP", "START", -1);
        store = new DeviceStore(getApplicationContext());
        wifi = new WifiSession(getApplicationContext());
        showSetup();
        run("Loading pairing…", store::load, saved -> {
            applyRegistry(saved, false);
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

    private void key(LinearLayout row, String text, String description, RemoteKey action, boolean primary) {
        if (!keys.contains(action)) return;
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
        fullButton("DBG", this::showDebug);
    }

    private void showRemote() {
        if (device == null || backend == null) { showSetup(); return; }
        screen(device.name() + " ▾");
        View heading = content.getChildAt(0);
        heading.setContentDescription(device.name() + " · Switch device");
        heading.setOnClickListener(v -> { if (!busy) chooseDevice(); });
        addStatus(device.typeLabel() + " · " + device.ip());
        addControls();
    }

    /** Settings are separate from the remote; opening a menu never requests Wi-Fi. */
    private void showSettings() {
        if (busy || device == null) return;
        String ongoing = RemoteOngoing.enabled(this) && notificationsAllowed()
                ? "Stop ongoing activity" : "Keep remote on watch";
        new AlertDialog.Builder(this).setTitle("Settings")
                .setItems(new String[]{"Check connection", "Manage device", ongoing, "DBG"}, (dialog, i) -> {
                    if (busy || device == null) return;
                    switch (i) {
                        case 0 -> checkConnection();
                        case 1 -> showDeviceSettings();
                        case 2 -> toggleOngoing();
                        case 3 -> showDebug();
                    }
                })
                .setNegativeButton("Close", null).show();
    }

    private void showDeviceSettings() {
        if (busy || device == null) return;
        DeviceStore.Device selected = device;
        new AlertDialog.Builder(this).setTitle(selected.name())
                .setItems(new String[]{"Rename device", "Change IP", "Re-pair this TV", "Forget device"},
                        (dialog, i) -> {
                            if (busy || device != selected) return;
                            switch (i) {
                                case 0 -> renameDevice();
                                case 1 -> askIp(selected.kind(), selected.name(), true);
                                case 2 -> pairAtIp(selected.kind(), selected.ip(), selected.name());
                                case 3 -> confirmForgetDevice(selected);
                            }
                        })
                .setNegativeButton("Back", (dialog, which) -> showSettings()).show();
    }

    private void confirmForgetDevice(DeviceStore.Device selected) {
        new AlertDialog.Builder(this).setTitle("Forget " + selected.name() + "?")
                .setMessage("Remove only this watch's saved pairing. Other devices are kept.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Forget", (dialog, which) -> run("Forgetting device…",
                        () -> store.forget(selected.id()), state -> applyRegistry(state, false))).show();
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
        run("Selecting device…", () -> store.select(selected.id()), state -> applyRegistry(state, false));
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
                    run("Saving name…", () -> store.update(renamed), state -> applyRegistry(state, false));
                }).show();
    }

    private void closeGoogleRemote() {
        if (backend instanceof GoogleTvBackend google) google.close();
    }

    private void applyRegistry(DeviceStore.State state, boolean check) {
        for (DeviceStore.Device previous : registry.devices()) {
            if (state.devices().stream().noneMatch(d -> d.id().equals(previous.id()))) {
                getPreferences(MODE_PRIVATE).edit().remove("volume." + previous.id()).apply();
                capabilityAttempted.remove(previous.id());
            }
        }
        registry = state;
        DeviceStore.Device active = state.active();
        if (active != null && device != null && active.id().equals(device.id()) && !active.ip().equals(device.ip())) {
            getPreferences(MODE_PRIVATE).edit().remove("volume." + active.id()).apply();
            capabilityAttempted.remove(active.id());
        }
        if (active == null) {
            closeGoogleRemote();
            device = null;
            backend = null;
            keys = FireTvBackend.basicKeys();
            RemoteOngoing.cancel(this);
            showSetup();
            return;
        }
        activate(active);
        // A selected device isn't necessarily connected. Don't wake the radio for a switch.
        setStatus("Selected · tap a key");
        if (check) capabilityAttempted.remove(active.id());
        refreshOngoing(true);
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
        key(bottom, "☰", "TV options", RemoteKey.MENU, false);
        LinearLayout media = row();
        key(media, "⏯", "Play or pause", RemoteKey.PLAY_PAUSE, false);
        Button settings = button("⚙", "REmote Watch settings", false, this::showSettings);
        settings.setTextSize(21);
        LinearLayout.LayoutParams settingsLayout = new LinearLayout.LayoutParams(dp(46), dp(46));
        settingsLayout.setMargins(dp(2), dp(2), dp(2), dp(2));
        media.addView(settings, settingsLayout);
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
            if (activityStarted && interactive) requestDebugWifi();
            idleHandler.postDelayed(debugWifiExpiry, DEBUG_WIFI_MS);
        } else {
            debugWifiUntil = 0;
            Diagnostics.event("WIFI_DEBUG", "DISABLED", -1);
            scheduleIdleRelease();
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

    private void pairAtIp(DeviceStore.Kind kind, String ip, String name) {
        if (kind == DeviceStore.Kind.GOOGLE_TV) {
            closeGoogleRemote();
            run("Requesting Google TV code…", () -> GoogleTvPairing.begin(wifi, ip, name), pairing -> {
                if (!activityStarted || !interactive) { worker.execute(pairing::close); setStatus("Pairing cancelled. Reopen and retry."); return; }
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
                    run("Saving IP…", () -> store.update(updated), state -> applyRegistry(state, false));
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
        if (getPreferences(MODE_PRIVATE).getBoolean("volume." + paired.id(), false)) {
            keys.add(RemoteKey.VOLUME_UP);
            keys.add(RemoteKey.VOLUME_DOWN);
            keys.add(RemoteKey.MUTE);
        }
        showRemote();
    }

    private void rememberCapabilities(Set<RemoteKey> learned) {
        if (device == null || learned == null) return;
        getPreferences(MODE_PRIVATE).edit()
                .putBoolean("volume." + device.id(), learned.contains(RemoteKey.VOLUME_UP)).apply();
        if (!keys.equals(learned)) {
            keys = learned;
            showRemote();
        }
    }

    private void checkConnection() {
        RemoteBackend target = backend;
        DeviceStore.Device selected = device;
        if (target == null || selected == null) return;
        run("Checking connection…", target::capabilities, result -> {
            if (target != backend) return;
            capabilityAttempted.add(selected.id());
            rememberCapabilities(result);
            setStatus("Connected · " + selected.ip());
        });
    }

    private static final class SendResult {
        final long elapsed;
        final Set<RemoteKey> learned;
        SendResult(long elapsed, Set<RemoteKey> learned) { this.elapsed = elapsed; this.learned = learned; }
    }

    private void send(RemoteKey key) {
        if (busy || !activityStarted || !interactive || backend == null || !keys.contains(key)) return;
        RemoteBackend target = backend;
        DeviceStore.Device selected = device;
        boolean learn = !capabilityAttempted.contains(selected.id())
                && !getPreferences(MODE_PRIVATE).contains("volume." + selected.id());
        long epoch = visibilityEpoch;
        run("Sending " + key.name() + "…", () -> {
            long start = Diagnostics.now();
            boolean ok = false;
            long elapsed;
            try {
                target.press(key);
                ok = true;
                elapsed = Diagnostics.now() - start;
            } finally {
                Diagnostics.command(target instanceof GoogleTvBackend, key, ok, Diagnostics.now() - start);
            }
            Set<RemoteKey> learned = null;
            // Do not probe a TV on launch/switch. Learn once after actual use.
            if (learn && epoch == visibilityEpoch) {
                try { learned = target.capabilities(); }
                catch (Exception e) { Diagnostics.event("CAPABILITIES", e.getClass().getSimpleName(), -1); }
            }
            return new SendResult(elapsed, learned);
        }, result -> {
            if (target != backend) return;
            if (learn) capabilityAttempted.add(selected.id());
            rememberCapabilities(result.learned);
            setStatus((target instanceof GoogleTvBackend ? "Socket sent · " : "Sent · ") + result.elapsed + " ms");
        });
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
        long epoch = visibilityEpoch;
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
                    try {
                        // Persisted registry updates must be reflected even if the screen went dark.
                        // Other results must not launch stale dialogs or trigger new network work.
                        if (result instanceof DeviceStore.State || (activityStarted && interactive && epoch == visibilityEpoch)) {
                            success.accept(result);
                        } else {
                            if (result instanceof GoogleTvPairing orphan) worker.execute(orphan::close);
                            setStatus("Ready · try again");
                        }
                    } catch (RuntimeException error) {
                        Diagnostics.failure("UI_CALLBACK", error, started);
                        setStatus("Could not update remote. Retry.");
                    } finally {
                        scheduleIdleRelease();
                    }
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
        if (activityStarted && interactive && !busy && !debugWifi && pendingGooglePair == null
                && wifi.hasLease()) idleHandler.postDelayed(wifiIdleRelease, WIFI_IDLE_MS);
    }

    private boolean isScreenInteractive() {
        PowerManager power = getSystemService(PowerManager.class);
        return power != null && power.isInteractive();
    }

    private void updateInteractive(boolean next) {
        if (!activityStarted || interactive == next) return;
        interactive = next;
        visibilityEpoch++;
        if (next) {
            wifi.start(); // no request until an actual command, discovery or explicit check
            Diagnostics.event("SCREEN", "ACTIVE", -1);
        } else {
            suspendNetwork();
        }
    }

    private void suspendNetwork() {
        idleHandler.removeCallbacks(wifiIdleRelease);
        cancelGooglePair("Pairing cancelled · reopen and retry.");
        // The debug lease is also foreground & screen-on only.
        if (debugWifi) setDebugWifi(false);
        closeGoogleRemote();
        wifi.stop();
        Diagnostics.event("SCREEN", "NETWORK_SUSPENDED", -1);
    }

    private boolean notificationsAllowed() {
        return Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
    }

    private void refreshOngoing(boolean mayAsk) {
        if (device == null || !RemoteOngoing.enabled(this)) {
            RemoteOngoing.cancel(this);
        } else if (notificationsAllowed()) {
            RemoteOngoing.publish(this, device.name());
        } else if (mayAsk && activityStarted && interactive
                && !getPreferences(MODE_PRIVATE).getBoolean("ongoing_permission_asked", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("ongoing_permission_asked", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFICATIONS);
        }
    }

    private void toggleOngoing() {
        if (RemoteOngoing.enabled(this) && notificationsAllowed()) {
            RemoteOngoing.setEnabled(this, false);
        } else {
            RemoteOngoing.setEnabled(this, true);
            getPreferences(MODE_PRIVATE).edit().remove("ongoing_permission_asked").apply();
        }
        refreshOngoing(true);
        if (!RemoteOngoing.enabled(this)) setStatus("Ongoing activity stopped");
        else if (notificationsAllowed()) setStatus("Ongoing activity enabled");
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQUEST_NOTIFICATIONS) {
            refreshOngoing(false);
            if (!notificationsAllowed()) setStatus("Allow notifications to keep the remote on your watch face.");
        }
    }

    @Override protected void onStart() {
        super.onStart();
        activityStarted = true;
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenState, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(screenState, filter);
        updateInteractive(isScreenInteractive());
        if (device != null) refreshOngoing(false);
    }

    @Override protected void onResume() {
        super.onResume();
        updateInteractive(isScreenInteractive());
        if (device != null) refreshOngoing(true);
    }

    @Override protected void onStop() {
        activityStarted = false;
        interactive = false;
        visibilityEpoch++;
        unregisterReceiver(screenState);
        suspendNetwork();
        super.onStop();
    }

    @Override protected void onDestroy() {
        cancelGooglePair("Pairing cancelled.");
        closeGoogleRemote();
        idleHandler.removeCallbacks(wifiIdleRelease);
        idleHandler.removeCallbacks(debugWifiExpiry);
        wifi.stop();
        worker.shutdown(); // in-flight discrete request may finish; no key is held.
        super.onDestroy();
    }
}
