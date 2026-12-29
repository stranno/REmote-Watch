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
import android.view.InputDevice;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import android.text.TextUtils;
import io.github.remotewatch.core.AppShortcut;
import io.github.remotewatch.core.CardSwipe;
import io.github.remotewatch.core.RelayPlaybackClient;
import io.github.remotewatch.core.OngoingLease;
import relay.remote.PlaybackWire;
import relay.remote.TrackWire;
import android.os.SystemClock;
import io.github.remotewatch.ui.RelayArc;
import io.github.remotewatch.core.PlaybackDisplay;
import io.github.remotewatch.core.RotarySteps;
import io.github.remotewatch.firetv.ShortcutStore;
import io.github.remotewatch.ui.RemoteDial;
import io.github.remotewatch.ui.CardHost;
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
    private static final int BG = Color.BLACK;
    private static final int PANEL = Color.rgb(37, 45, 54);
    private static final int[] COLORS = {0xff78d8c5, 0xff79beff, 0xffc19bff, 0xffffb366, 0xffff7e82, Color.WHITE};
    private static final int[] COLOR_NAMES = {R.string.accent_teal, R.string.accent_blue, R.string.accent_purple,
            R.string.accent_orange, R.string.accent_red, R.string.accent_white};
    private int accent;
    private static final int MUTED = Color.rgb(167, 181, 190);
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayList<Button> buttons = new ArrayList<>();
    private boolean busy;
    private LinearLayout content;
    private TextView status;
    private GradientDrawable activityDot;
    private boolean operationFailed;
    private boolean option(String key, boolean fallback) {
        return getPreferences(MODE_PRIVATE).getBoolean(key, fallback);
    }

    private android.widget.Switch preference(int label, String key, boolean fallback) {
        android.widget.Switch item = new android.widget.Switch(this);
        item.setSwitchPadding(dp(6));
        item.setText(label);
        item.setTextColor(Color.WHITE);
        item.setTextSize(13);
        item.setMinHeight(dp(44));
        item.setChecked(option(key, fallback));
        item.setOnCheckedChangeListener((v, checked) ->
                getPreferences(MODE_PRIVATE).edit().putBoolean(key, checked).apply());
        return item;
    }
    private String statusMessage = "";
    private RemoteDial dial;
    private enum Page { SETUP, REMOTE, CARDS, MEDIA, APPS, DEVICES, SETTINGS, GESTURES, RELAY, CONTROLS, APPEARANCE, SESSION, TV }
    private Page page = Page.SETUP;
    private ShortcutStore shortcuts;
    private final RotarySteps rotary = new RotarySteps();
    private boolean rotaryInFlight;
    private long lastRotaryAt;
    private static final long ROTARY_PENDING_MS = 900L;
    private DeviceStore store;
    private WifiSession wifi;
    private final Handler idleHandler = new Handler(Looper.getMainLooper());
    private RelayPlaybackClient relayClient;
    private PlaybackWire.Snapshot relaySnapshot;
    // Keep the last Ongoing estimate independent of the visible Relay card.
    private final OngoingLease ongoingLease = new OngoingLease();
    private PlaybackWire.Snapshot ongoingSnapshot;
    private long ongoingPublishedAt = -1;
    private long relayReceivedAt;
    private volatile long relayGeneration;
    private boolean relayInFlight, relayResumed;
    private TextView relayLeft, relayEnd, relayPosition;
    private RelayArc relayProgress;
    private Button relayToggle, relayChapters, relayRefresh, audioTracks, textTracks;
    private AlertDialog trackPicker;
    private String relayNotice = "";
    private static final long RELAY_POLL_MS = 12_000;
    private final Runnable relayPoll = () -> relayRequest("STATE", null, -1);
    private final Runnable relayTick = new Runnable() {
        @Override public void run() {
            if (!relayCardActive() || relaySnapshot == null) return;
            renderRelayCard();
            if (relayAge() <= PlaybackWire.MAX_ESTIMATE_MS) idleHandler.postDelayed(this, 1000);
        }
    };
    private static final long WIFI_IDLE_MS = 15_000L;
    private static final long DEBUG_WIFI_MS = 10 * 60_000L;
    private boolean debugWifi;
    private long debugWifiUntil;
    private final Runnable wifiIdleRelease = () -> {
        if (wifi != null && canReleaseIdleWifi()) {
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
    private final Runnable googlePairExpiry = () -> cancelGooglePair(getString(R.string.ui_pairing_expired_request_a_new_code));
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
        accent = getPreferences(MODE_PRIVATE).getInt("accent", COLORS[0]);
        Diagnostics.enable(getPreferences(MODE_PRIVATE).getBoolean("dbg", true));
        Diagnostics.event("APP", "START", -1);
        RemoteOngoing.beginSession(this);
        ongoingLease.touch(SystemClock.elapsedRealtime());
        store = new DeviceStore(getApplicationContext());
        shortcuts = new ShortcutStore(getApplicationContext());
        wifi = new WifiSession(getApplicationContext());
        relayClient = new RelayPlaybackClient(getApplicationContext(), wifi);
        showSetup();
        run(getString(R.string.ui_loading_pairing), store::load, saved -> {
            applyRegistry(saved, false);
        });
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void screen(String title) {
        if (page != Page.RELAY) stopRelayCard();
        buttons.clear();
        dial = null;
        activityDot = null;
        status = null;
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setBackgroundColor(BG);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        if (page == Page.CARDS) content.setPadding(dp(24), dp(12), dp(24), dp(10));
        else content.setPadding(dp(18), dp(20), dp(18), dp(24));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        // On list pages, only the separately configurable leftward swipe is
        // recognized. Vertical scrolling and native rightward Back stay untouched.
        if (page == Page.SETUP) setContentView(scroll);
        else {
            CardHost host = cardHost(false);
            host.setBackgroundColor(BG);
            if (page == Page.RELAY) {
                relayProgress = new RelayArc(accent, dp(3));
                host.setForeground(relayProgress);
                content.setPadding(dp(21), dp(10), dp(21), dp(24));
            } else relayProgress = null;
            host.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
            setContentView(host);
        }
        if (page != Page.SETUP && option("animations", true)) {
            content.setAlpha(.65f);
            content.animate().alpha(1f).setDuration(135).start();
        }
        TextView heading = label(title, 14, accent);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        content.addView(heading, new LinearLayout.LayoutParams(-1, -2));
        if (page != Page.SETUP) {
            heading.setMinHeight(dp(page == Page.CARDS ? 28 : 34));
            heading.setContentDescription(title + " · " + getString(R.string.ui_return_to_remote));
            heading.setOnClickListener(v -> { if (!busy) showRemote(); });
        }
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
        statusMessage = text;
        if (status != null) {
            status.setText(page == Page.REMOTE ? compactStatus(text) : text);
            updateDialStatus();
            if (page == Page.REMOTE) status.setContentDescription(text + " · " + getString(R.string.ui_show_status));
        }
    }

    private void updateDialStatus() {
        if (page != Page.REMOTE || activityDot == null || status == null) return;
        activityDot.setColor(busy ? 0xffffc369 : operationFailed ? 0xffff887e : accent);
        status.setVisibility(status.length() == 0 ? View.GONE : View.VISIBLE);
        status.setTextColor(operationFailed ? 0xffffaaa2 : MUTED);
    }

    private String compactStatus(String value) {
        if (value.equals(getString(R.string.ui_selected_tap_a_key))
                || value.equals(getString(R.string.ui_sending))
                || value.startsWith(getString(R.string.ui_connected) + " · ")) return "";
        for (int id : new int[]{R.string.ui_socket_sent, R.string.ui_sent}) {
            if (value.equals(getString(id))) return "";
            String prefix = getString(id) + " · ";
            if (value.startsWith(prefix) && value.endsWith(" ms"))
                return option("latency", false) ? value.substring(prefix.length()) : "";
        }
        return value;
    }

    private RippleDrawable surface(int fill, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(fill);
        background.setCornerRadius(dp(radius));
        return new RippleDrawable(ColorStateList.valueOf((accent & 0x00ffffff) | 0x44000000), background, null);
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
        b.setBackground(surface(primary ? accent : PANEL, 18));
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

    private Button iconButton(int resource, String description, boolean primary, Runnable click) {
        Button b = button("", description, primary, click);
        android.graphics.drawable.Drawable icon = getDrawable(resource).mutate();
        icon.setTint(primary ? BG : Color.WHITE);
        android.graphics.drawable.LayerDrawable layers = new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[]{surface(primary ? accent : PANEL, 18), icon});
        layers.setLayerGravity(1, Gravity.CENTER);
        layers.setLayerSize(1, dp(23), dp(23));
        b.setBackground(layers);
        return b;
    }

    private void key(LinearLayout row, int icon, String description, RemoteKey action, boolean primary) {
        if (!keys.contains(action)) return;
        Button b = iconButton(icon, description, primary, () -> send(action));
        b.setHapticFeedbackEnabled(option("haptics", true));
        b.setOnClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
            send(action);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(46), dp(46));
        lp.setMargins(dp(2), dp(2), dp(2), dp(2));
        row.addView(b, lp);
    }

    private void showSetup() {
        page = Page.SETUP;
        screen("REmote Watch");
        addStatus(getString(R.string.ui_choose_a_device_or_pair_a_tv));
        fullButton(getString(R.string.ui_my_tvs) + " (" + registry.devices().size() + ")", this::chooseDevice);
        fullButton(getString(R.string.ui_add_device), this::addDevice);
        fullButton(getString(R.string.diagnostics), this::showDebug);
    }

    private void showRemote() {
        if (device == null || backend == null) { showSetup(); return; }
        stopRelayCard();
        page = Page.REMOTE;
        buttons.clear();
        content = null;
        CardHost host = cardHost(true);
        host.setBackgroundColor(BG);
        dial = new RemoteDial(this, keys, this::send, this::showCards, accent,
                option("haptics", true), option("animations", true));
        dial.setEnabled(!busy);
        host.addView(dial, new FrameLayout.LayoutParams(-1, -1));

        // Two compact overlays at the extreme north/south, leaving the full ring interactive.
        int width = Math.min(getResources().getDisplayMetrics().widthPixels,
                getResources().getDisplayMetrics().heightPixels) * 55 / 100;
        TextView heading = label(device.name() + " ▾", 12, accent);
        heading.setSingleLine(true);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        heading.setPadding(dp(3), 0, dp(3), 0);
        activityDot = new GradientDrawable();
        activityDot.setShape(GradientDrawable.OVAL);
        activityDot.setBounds(0, 0, dp(6), dp(6));
        heading.setCompoundDrawablesRelative(activityDot, null, null, null);
        heading.setCompoundDrawablePadding(dp(3));
        heading.setPadding(dp(7), 0, dp(5), 0);
        heading.setBackground(surface(0xff10191f, 12));
        heading.setContentDescription(device.name() + " · " + getString(R.string.ui_my_tvs));
        heading.setOnClickListener(v -> { if (!busy) showDevicesCard(); });
        FrameLayout.LayoutParams top = new FrameLayout.LayoutParams(width, dp(22), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        top.topMargin = dp(4);
        host.addView(heading, top);

        status = label(compactStatus(statusMessage), 10, MUTED);
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setPadding(dp(3), 0, dp(3), 0);
        status.setBackground(surface(BG, 12));
        status.setContentDescription(statusMessage + " · " + getString(R.string.ui_show_status));
        status.setOnClickListener(v -> { if (!busy) showLastStatus(); });
        FrameLayout.LayoutParams bottom = new FrameLayout.LayoutParams(width, dp(22), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        bottom.bottomMargin = dp(4);
        host.addView(status, bottom);
        updateDialStatus();
        setContentView(host);
        dial.requestFocus();
    }

    private boolean gesturesEnabled() {
        return getPreferences(MODE_PRIVATE).getBoolean("gestures_enabled", true);
    }

    private CardSwipe.Destination gestureTarget(CardSwipe.Binding binding, boolean effective) {
        if (binding == null) return CardSwipe.Destination.DISABLED;
        String saved = getPreferences(MODE_PRIVATE).getString(binding.preferenceKey(),
                getPreferences(MODE_PRIVATE).getString(binding.previousPreferenceKey(), null));
        return effective ? binding.effectiveTarget(gesturesEnabled(), saved) : binding.target(saved);
    }

    private CardHost cardHost(boolean remote) {
        final Page origin = page;
        return new CardHost(this, direction -> page == origin && !busy && device != null &&
                activityStarted && interactive &&
                gestureTarget(CardSwipe.binding(remote, direction), true) != CardSwipe.Destination.DISABLED,
                direction -> openGestureCard(gestureTarget(CardSwipe.binding(remote, direction), true)));
    }

    private void openGestureCard(CardSwipe.Destination target) {
        if (busy || device == null || !activityStarted || !interactive) return;
        // Switching local cards does not request Wi-Fi or send a TV key.
        rotary.clear();
        switch (target) {
            case REMOTE -> { if (page != Page.REMOTE) showRemote(); }
            case MEDIA -> { if (page != Page.MEDIA) showMediaCard(); }
            case APPS -> { if (page != Page.APPS) showAppsCard(); }
            case DEVICES -> { if (page != Page.DEVICES) showDevicesCard(); }
            case SETTINGS -> { if (page != Page.SETTINGS) showSettings(); }
            case CARDS -> { if (page != Page.CARDS) showCards(); }
            case RELAY -> { if (page != Page.RELAY) showRelayCard(); }
            case DISABLED -> {}
        }
    }

    private void showLastStatus() {
        new AlertDialog.Builder(this).setTitle(getString(R.string.ui_status)).setMessage(statusMessage)
                .setPositiveButton(getString(R.string.ui_close), null).show();
    }

    /** The prominent grid sector remains available even with every gesture disabled. */
    private void showCards() {
        if (busy || device == null) return;
        rotary.clear();
        page = Page.CARDS;
        screen("‹ " + getString(R.string.ui_cards));
        LinearLayout first = row();
        cardButton(first, getString(R.string.ui_media), this::showMediaCard);
        cardButton(first, getString(R.string.ui_apps), this::showAppsCard);
        LinearLayout second = row();
        cardButton(second, getString(R.string.ui_my_tvs), this::showDevicesCard);
        cardButton(second, getString(R.string.ui_settings), this::showSettings);
        LinearLayout third = row();
        long age = relayAge();
        long left = ongoingSnapshot != null && relayClient.paired(device.id())
                && age <= PlaybackWire.MAX_ESTIMATE_MS && ongoingSnapshot.state == PlaybackWire.State.PLAYING
                ? ongoingSnapshot.remaining(age) : -1;
        String caption = left > 0 ? "Relay · ≈ " + PlaybackDisplay.time(left) : getString(R.string.ui_relay_playback);
        cardButton(third, caption, this::showRelayCard);
        Button relay = buttons.get(buttons.size() - 1);
        relay.setTextColor(accent);
        relay.setBackground(surface(0xff17282b, 20));
    }

    private void cardButton(LinearLayout row, String title, Runnable click) {
        Button item = button(title, title, false, click);
        item.setTextSize(13);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(52), 1f);
        lp.setMargins(dp(2), dp(3), dp(2), dp(3));
        row.addView(item, lp);
    }

    private boolean relayCardActive() {
        return page == Page.RELAY && device != null && activityStarted && interactive && relayResumed;
    }

    private void stopRelayCard() {
        relayGeneration++;
        if (trackPicker != null) {
            trackPicker.dismiss();
            trackPicker = null;
        }
        idleHandler.removeCallbacks(relayPoll);
        idleHandler.removeCallbacks(relayTick);
        relaySnapshot = null;
        relayInFlight = false;
        relayNotice = "";
    }

    private void showRelayCard() {
        if (busy || device == null) return;
        stopRelayCard();
        rotary.clear();
        page = Page.RELAY;
        screen("‹ Relay");
        boolean paired = relayClient.paired(device.id());
        if (paired) content.addView(label(getString(R.string.ui_time_remaining), 11, MUTED));
        relayLeft = label("—", 29, accent);
        relayLeft.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        content.addView(relayLeft, new LinearLayout.LayoutParams(-1, -2));
        relayEnd = label(getString(R.string.relay_end_unknown), 13, Color.WHITE);
        content.addView(relayEnd, new LinearLayout.LayoutParams(-1, -2));
        relayLeft.setMaxLines(1);
        relayLeft.setAutoSizeTextTypeUniformWithConfiguration(14, 30, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        relayLeft.getLayoutParams().height = dp(38);
        relayEnd.setTextSize(11);
        relayEnd.setMaxLines(1);
        relayEnd.setAutoSizeTextTypeUniformWithConfiguration(9, 12, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        relayEnd.getLayoutParams().height = dp(20);
        LinearLayout controls = row();
        relayToggle = button(getString(R.string.ui_play), getString(R.string.ui_play_or_pause_relay), true, this::toggleRelayPlayback);
        relayToggle.setTextSize(13);
        relayToggle.setMaxLines(2);
        controls.addView(relayToggle, new LinearLayout.LayoutParams(0, dp(44), 1f));
        relayRefresh = iconButton(R.drawable.media_refresh, getString(R.string.ui_refresh_relay_playback), false, () -> relayRequest("STATE", null, -1));
        LinearLayout.LayoutParams refresh = new LinearLayout.LayoutParams(dp(42), dp(44));
        refresh.setMargins(dp(4), 0, 0, 0);
        controls.addView(relayRefresh, refresh);
        addStatus("");
        relayPosition = label("— / —", 12, MUTED);
        content.addView(relayPosition, new LinearLayout.LayoutParams(-1, -2));
        if (!paired) {
            controls.setVisibility(View.GONE);
            relayPosition.setVisibility(View.GONE);
            relayLeft.setVisibility(View.GONE);
            relayEnd.setVisibility(View.GONE);
        }
        fullButton(getString(R.string.tracks_audio), () -> loadTracks(TrackWire.Kind.AUDIO));
        audioTracks = buttons.get(buttons.size() - 1);
        fullButton(getString(R.string.tracks_text), () -> loadTracks(TrackWire.Kind.TEXT));
        textTracks = buttons.get(buttons.size() - 1);
        if (!paired) {
            audioTracks.setVisibility(View.GONE);
            textTracks.setVisibility(View.GONE);
        }
        fullButton(getString(R.string.ui_chapters), this::showRelayChapters);
        relayChapters = buttons.get(buttons.size() - 1);
        if (paired) fullButton(getString(R.string.ui_settings) + " · Relay", this::relayOptions);
        else fullButton(getString(R.string.ui_pair_watch), this::pairRelay);
        relayNotice = paired ? getString(R.string.ui_start_relay_playback) : getString(R.string.ui_pair_in_relay_settings_first);
        renderRelayCard();
        if (paired && relayCardActive()) scheduleRelayPoll(0);
    }

    private void relayOptions() {
        if (device == null || busy || relayInFlight) return;
        DeviceStore.Device owner = device;
        AlertDialog options = new AlertDialog.Builder(this).setTitle("Relay · " + owner.name())
                .setItems(new String[]{getString(R.string.ui_re_pair_watch), getString(R.string.ui_forget_relay)},
                        (dialog, index) -> {
                            if (device != owner || !relayCardActive() || busy || relayInFlight) return;
                            if (index == 0) pairRelay();
                            else forgetRelay();
                        }).setNegativeButton(R.string.ui_cancel, null).create();
        options.show();
    }

    private long relayAge() { return Math.max(0, SystemClock.elapsedRealtime() - relayReceivedAt); }

    private void renderRelayCard() {
        if (page != Page.RELAY || relayLeft == null) return;
        PlaybackWire.Snapshot value = relaySnapshot;
        long age = relayAge();
        boolean fresh = value != null && age <= PlaybackWire.MAX_ESTIMATE_MS;
        boolean paired = device != null && relayClient.paired(device.id());
        if (value == null) {
            relayLeft.setText("—");
            relayEnd.setText(R.string.relay_end_unknown);
            relayPosition.setText("— / —");
            relayProgress.setProgress(-1);
        } else {
            long remaining = value.remaining(age);
            long position = value.estimate(age);
            String left = PlaybackDisplay.time(remaining);
            relayLeft.setText(!fresh && remaining >= 0 ? getString(R.string.relay_remaining_approx, left) : left);
            String now = android.text.format.DateFormat.getTimeFormat(this).format(new java.util.Date());
            String end = remaining >= 0 && value.state == PlaybackWire.State.PLAYING && fresh
                    ? "≈ " + android.text.format.DateFormat.getTimeFormat(this)
                    .format(new java.util.Date(System.currentTimeMillis() + remaining)) : "—";
            relayEnd.setText(getString(R.string.relay_clocks, now, end));
            relayPosition.setText(getString(R.string.relay_progress, PlaybackDisplay.time(position), PlaybackDisplay.time(value.durationMs)));
            relayProgress.setProgress(PlaybackDisplay.progress(position, value.durationMs));
        }
        if (status != null) status.setText(!relayNotice.isEmpty() ? relayNotice : !fresh ? getString(R.string.ui_snapshot_stale_refresh) :
                UiText.state(this, value.state) + " · " + (age / 1000) + " s");
        relayToggle.setText(value != null && value.playWhenReady ? getString(R.string.ui_pause) : getString(R.string.ui_play));
        relayToggle.setContentDescription(relayToggle.getText() + " Relay");
        audioTracks.setEnabled(fresh && !relayInFlight && !busy);
        textTracks.setEnabled(fresh && !relayInFlight && !busy);
        relayToggle.setEnabled(fresh && !relayInFlight && !busy);
        int count = value == null ? 0 : value.chapters().length;
        relayChapters.setVisibility(count > 0 ? View.VISIBLE : View.GONE);
        relayChapters.setText(count == 0 ? getString(R.string.ui_chapters) + " · —" : getString(R.string.ui_chapters) + " (" + count + ")");
        relayChapters.setContentDescription(relayChapters.getText());
        relayChapters.setEnabled(fresh && count > 0 && value.seekable && !relayInFlight && !busy);
        relayRefresh.setEnabled(paired && !relayInFlight && !busy);
    }

    private void scheduleRelayPoll(long delay) {
        idleHandler.removeCallbacks(relayPoll);
        if (relayCardActive() && relayClient.paired(device.id())) idleHandler.postDelayed(relayPoll, delay);
    }

    private record TrackAction(TrackWire.Kind kind, String revision, int index) {}

    private void loadTracks(TrackWire.Kind kind) {
        PlaybackWire.Snapshot current = relaySnapshot;
        if (current == null || busy || relayInFlight || relayAge() > PlaybackWire.MAX_ESTIMATE_MS) return;
        relayRequest("TRACKS", current.session, -1, new TrackAction(kind, "-", -1));
    }

    private String trackLabel(int number, TrackWire.Row track) {
        java.util.Locale locale = getResources().getConfiguration().getLocales().get(0);
        String language = "und".equalsIgnoreCase(track.language()) ? getString(R.string.tracks_und)
                : java.util.Locale.forLanguageTag(track.language()).getDisplayName(locale);
        if (language.isEmpty()) language = track.language();
        StringBuilder label = new StringBuilder().append(number).append(" · ").append(language);
        if (!track.codec().equals("-")) label.append(" · ").append(track.codec());
        if (track.channels() > 0) label.append(" · ").append(getString(R.string.tracks_channels, track.channels()));
        if ((track.flags() & TrackWire.FORCED) != 0) label.append(" · ").append(getString(R.string.tracks_forced));
        if ((track.flags() & TrackWire.COMMENTARY) != 0) label.append(" · ").append(getString(R.string.tracks_comment));
        if ((track.flags() & TrackWire.DESCRIPTION) != 0) label.append(" · ").append(getString(R.string.tracks_description));
        if ((track.flags() & TrackWire.CAPTIONS) != 0) label.append(" · ").append(getString(R.string.tracks_cc));
        return label.toString();
    }

    private void showTrackPicker(String session, TrackWire.Kind kind, TrackWire.Page menu) {
        if (menu.rows().isEmpty()) {
            relayNotice = getString(R.string.tracks_empty);
            scheduleRelayPoll(RELAY_POLL_MS);
            return;
        }
        boolean text = kind == TrackWire.Kind.TEXT;
        int offset = text ? 1 : 0;
        String[] labels = new String[menu.total() + offset];
        int active = text ? 0 : -1;
        if (text) labels[0] = getString(R.string.tracks_off);
        for (int i = 0; i < menu.total(); i++) {
            TrackWire.Row row = menu.rows().get(i);
            labels[i + offset] = trackLabel(i + 1, row);
            if (row.selected()) active = i + offset;
        }
        android.widget.ArrayAdapter<String> items = new android.widget.ArrayAdapter<>(
                this, android.R.layout.simple_list_item_single_choice, labels) {
            @Override public View getView(int position, View recycled, android.view.ViewGroup parent) {
                TextView row = (TextView) super.getView(position, recycled, parent);
                row.setSingleLine(false);
                row.setTextSize(13);
                row.setMinHeight(dp(48));
                row.setPaddingRelative(dp(8), dp(6), dp(8), dp(6));
                row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, -2));
                return row;
            }
        };
        long generation = relayGeneration;
        AlertDialog picker = new AlertDialog.Builder(this)
                .setTitle(text ? R.string.tracks_text : R.string.tracks_audio)
                .setSingleChoiceItems(items, active, (dialog, pos) -> {
                    if (generation == relayGeneration && relayCardActive() && relaySnapshot != null
                            && session.equals(relaySnapshot.session) && !busy && !relayInFlight) {
                        relayRequest("SELECT", session, -1, new TrackAction(kind, menu.revision(), pos + 1 - offset));
                    }
                    dialog.dismiss();
                }).setNegativeButton(R.string.ui_cancel, null).create();
        trackPicker = picker;
        picker.setOnDismissListener(d -> {
            if (trackPicker == picker) trackPicker = null;
            if (generation == relayGeneration && !relayInFlight) scheduleRelayPoll(0);
        });
        picker.show();
    }

    private void relayRequest(String verb, String session, long chapter) {
        relayRequest(verb, session, chapter, null);
    }

    private void relayRequest(String verb, String session, long chapter, TrackAction action) {
        if (!relayCardActive() || !relayClient.paired(device.id()) || relayInFlight) return;
        if (busy) {
            if ("STATE".equals(verb)) scheduleRelayPoll(1000);
            return;
        }
        DeviceStore.Device selected = device;
        long generation = relayGeneration, epoch = visibilityEpoch;
        relayInFlight = true;
        idleHandler.removeCallbacks(relayPoll);
        idleHandler.removeCallbacks(wifiIdleRelease);
        relayNotice = "STATE".equals(verb) && relaySnapshot != null ? "" : getString(R.string.ui_connecting_to_relay);
        renderRelayCard();
        worker.execute(() -> {
            long started = Diagnostics.now();
            PlaybackWire.Snapshot result = null;
            TrackWire.Page menu = null;
            String errorText = null;
            try {
                if (generation != relayGeneration || epoch != visibilityEpoch) throw new java.io.IOException("Inactive");
                io.github.remotewatch.core.CommandGuard guard =
                        () -> generation == relayGeneration && epoch == visibilityEpoch;
                if (action == null)
                    result = relayClient.request(selected.id(), selected.ip(), verb, session, chapter, guard);
                else if (action.index() < 0)
                    menu = relayClient.tracks(selected.id(), selected.ip(), session, action.kind(), guard);
                else
                    result = relayClient.selectTrack(selected.id(), selected.ip(), session, action.kind(),
                            action.revision(), action.index(), guard);
                Diagnostics.event("RELAY_PLAYBACK", verb + "_OK", Diagnostics.now() - started);
            } catch (Exception error) {
                Diagnostics.failure("RELAY_PLAYBACK", error, started);
                if (error instanceof TrackWire.Unsupported) errorText = getString(R.string.tracks_update);
                else if (error instanceof TrackWire.Stale) errorText = getString(R.string.tracks_changed);
                else if (error instanceof RelayPlaybackClient.TooManyTracks) errorText = getString(R.string.tracks_limit);
                else if (error instanceof javax.net.ssl.SSLHandshakeException) errorText = getString(R.string.ui_tls_changed_re_pair_relay);
                else if (error instanceof java.net.ConnectException) errorText = getString(R.string.ui_start_playback_tap_refresh);
                else if (error instanceof java.io.IOException && error.getMessage() != null &&
                        error.getMessage().startsWith("Relay: ")) errorText = UiText.failure(this, error);
                else errorText = getString(R.string.ui_relay_unreachable_refresh);
            }
            PlaybackWire.Snapshot snapshot = result;
            TrackWire.Page choices = menu;
            String error = errorText;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (generation != relayGeneration || epoch != visibilityEpoch || device != selected || !relayCardActive()) {
                    // A late response never updates a different card or sends another request.
                    if (!busy && !relayInFlight) scheduleIdleRelease();
                    return;
                }
                relayInFlight = false;
                relayNotice = error == null ? "" : error;
                if (choices != null) {
                    showTrackPicker(session, action.kind(), choices);
                } else if (snapshot != null) {
                    if (action != null) relayNotice = getString(R.string.tracks_accepted);
                    relaySnapshot = snapshot;
                    relayReceivedAt = SystemClock.elapsedRealtime();
                    ongoingSnapshot = snapshot;
                    ongoingLease.observe(relayReceivedAt, snapshot.state == PlaybackWire.State.PLAYING,
                            snapshot.remaining(0));
                    refreshOngoing(false);
                    idleHandler.removeCallbacks(relayTick);
                    idleHandler.post(relayTick);
                    scheduleRelayPoll(RELAY_POLL_MS);
                } else if (action != null) {
                    // Older TVs reject the extension. Keep their existing playback controls usable.
                    scheduleRelayPoll(RELAY_POLL_MS);
                } else {
                    relaySnapshot = null;
                    idleHandler.removeCallbacks(relayTick);
                    // Do not repeatedly wake Wi-Fi when the TV is not playing or is unreachable.
                    clearOngoingPlayback();
                    refreshOngoing(false);
                }
                renderRelayCard();
                scheduleIdleRelease();
            });
        });
    }

    private void toggleRelayPlayback() {
        PlaybackWire.Snapshot value = relaySnapshot;
        if (value == null || relayAge() > PlaybackWire.MAX_ESTIMATE_MS) return;
        relayRequest(value.playWhenReady ? "PAUSE" : "PLAY", value.session, -1);
    }

    private void showRelayChapters() {
        PlaybackWire.Snapshot value = relaySnapshot;
        if (value == null || relayInFlight || relayAge() > PlaybackWire.MAX_ESTIMATE_MS || !value.seekable) return;
        long[] chapters = value.chapters();
        if (chapters.length == 0) return;
        String[] labels = new String[chapters.length];
        long position = value.estimate(relayAge());
        int current = -1;
        for (int i = 0; i < chapters.length; i++) {
            labels[i] = (i + 1) + " · " + PlaybackDisplay.time(chapters[i]);
            if (chapters[i] <= position) current = i;
        }
        idleHandler.removeCallbacks(relayPoll);
        AlertDialog chaptersDialog = new AlertDialog.Builder(this).setTitle(getString(R.string.ui_chapters))
                .setSingleChoiceItems(labels, current, (dialog, i) -> {
                    dialog.dismiss();
                    PlaybackWire.Snapshot latest = relaySnapshot;
                    if (latest != null && latest.session.equals(value.session) && latest.seekable &&
                            latest.hasChapter(chapters[i]) && relayAge() <= PlaybackWire.MAX_ESTIMATE_MS)
                        relayRequest("CHAPTER", value.session, chapters[i]);
                }).setNegativeButton(getString(R.string.ui_cancel), null).create();
        chaptersDialog.setOnDismissListener(d -> {
            if (!relayInFlight && relaySnapshot != null) scheduleRelayPoll(RELAY_POLL_MS);
        });
        chaptersDialog.show();
    }

    private void pairRelay() {
        if (busy || relayInFlight || device == null || !relayCardActive()) return;
        DeviceStore.Device selected = device;
        stopRelayCard();
        new AlertDialog.Builder(this).setTitle(getString(R.string.ui_pair_relay))
                .setMessage(getString(R.string.ui_on_the_tv_relay_general_settings_watch_p))
                .setNegativeButton(getString(R.string.ui_cancel), (d, w) -> scheduleRelayPoll(0))
                .setPositiveButton(getString(R.string.ui_connect), (d, w) -> {
                    if (!relayCardActive() || device != selected) return;
                    run(getString(R.string.ui_reading_relay_fingerprint), () -> relayClient.inspect(selected.ip()), fingerprint ->
                            confirmRelayPair(selected, fingerprint));
                }).show();
    }

    private void confirmRelayPair(DeviceStore.Device selected, String fingerprint) {
        if (!relayCardActive() || device != selected) return;
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(8), dp(4), dp(8), dp(4));
        form.addView(label(getString(R.string.ui_compare_with_tv) + "\n" + PlaybackWire.fingerprintDisplay(fingerprint), 13, accent));
        EditText code = new EditText(this);
        protectPairingCode(code);
        code.setSingleLine(true); code.setHint(getString(R.string.ui_tv_pin));
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
        code.setFilters(new android.text.InputFilter[]{ new android.text.InputFilter.LengthFilter(6) });
        form.addView(code);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(getString(R.string.ui_match_fingerprint))
                .setView(form).setNegativeButton(getString(R.string.ui_cancel), null).setPositiveButton(getString(R.string.ui_match_pair), null).create();
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            String pin = code.getText().toString();
            if (!PlaybackWire.isPin(pin)) { code.setError(getString(R.string.ui_six_digits)); return; }
            if (!relayCardActive() || device != selected) { dialog.dismiss(); return; }
            dialog.dismiss();
            run(getString(R.string.ui_pairing_relay), () -> { relayClient.pair(selected.id(), selected.ip(), fingerprint, pin); return true; },
                    ignored -> {
                        clearOngoingPlayback();
                        refreshOngoing(false);
                        showRelayCard();
                        relayNotice = getString(R.string.ui_paired_start_playback);
                        idleHandler.removeCallbacks(relayPoll);
                        renderRelayCard();
                    });
        }));
        dialog.show();
    }

    private void forgetRelay() {
        if (device == null || busy || relayInFlight) return;
        DeviceStore.Device selected = device;
        new AlertDialog.Builder(this).setTitle(getString(R.string.ui_forget_relay_pairing))
                .setMessage(getString(R.string.ui_you_can_also_revoke_access_in_relay_on_t))
                .setNegativeButton(getString(R.string.ui_cancel), null)
                .setPositiveButton(getString(R.string.ui_forget), (dialog, which) -> {
                    if (device != selected || !relayCardActive()) return;
                    relayClient.forget(selected.id());
                    clearOngoingPlayback();
                    refreshOngoing(false);
                    showRelayCard();
                }).show();
    }

    private void showMediaCard() {
        if (busy || device == null) return;
        if (page != Page.MEDIA) rotary.clear();
        page = Page.MEDIA;
        screen("‹ " + getString(R.string.ui_media));
        addStatus(statusMessage);
        LinearLayout transport = row();
        key(transport, R.drawable.media_play_pause, getString(R.string.ui_play_or_pause), RemoteKey.PLAY_PAUSE, true);
        key(transport, R.drawable.media_menu, getString(R.string.ui_tv_options), RemoteKey.MENU, false);
        LinearLayout nav = row();
        key(nav, R.drawable.media_back, getString(R.string.ui_back), RemoteKey.BACK, false);
        key(nav, R.drawable.media_home, getString(R.string.ui_home), RemoteKey.HOME, false);
        if (keys.contains(RemoteKey.VOLUME_UP)) {
            LinearLayout volume = row();
            key(volume, R.drawable.media_volume_down, getString(R.string.ui_volume_down), RemoteKey.VOLUME_DOWN, false);
            key(volume, R.drawable.media_mute, getString(R.string.ui_mute), RemoteKey.MUTE, false);
            key(volume, R.drawable.media_volume_up, getString(R.string.ui_volume_up), RemoteKey.VOLUME_UP, false);
        } else {
            fullButton(getString(R.string.ui_check_volume_support), this::checkConnection);
            if (!getPreferences(MODE_PRIVATE).contains("volume." + device.id())
                    && capabilityAttempted.add(device.id())) checkConnection();
        }
    }

    private void showDevicesCard() {
        if (busy || device == null) return;
        rotary.clear();
        page = Page.DEVICES;
        screen("‹ " + getString(R.string.ui_my_tvs));
        for (DeviceStore.Device item : registry.devices()) {
            boolean active = device.id().equals(item.id());
            String title = (active ? "●  " : "") + item.name() + "\n" + item.typeLabel();
            Button tv = button(title, title + " · " + getString(R.string.hold_edit), active, () -> selectDevice(item));
            tv.setTextSize(13);
            tv.setCompoundDrawablesRelativeWithIntrinsicBounds(item.kind() == DeviceStore.Kind.FIRE_TV
                    ? R.drawable.tv_fire : R.drawable.tv_google, 0, 0, 0);
            tv.setCompoundDrawableTintList(ColorStateList.valueOf(active ? BG : accent));
            tv.setPadding(dp(9), 0, dp(7), 0);
            tv.setMaxLines(2);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setOnLongClickListener(v -> { editTv(item); return true; });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(54));
            lp.setMargins(dp(4), dp(3), dp(4), dp(3));
            content.addView(tv, lp);
        }
        fullButton("+ " + getString(R.string.ui_add_device), this::addDevice);
        addStatus(statusMessage);
    }

    private void editTv(DeviceStore.Device item) {
        if (busy) return;
        String[] actions = {getString(R.string.ui_rename_device), getString(R.string.move_up),
                getString(R.string.move_down), getString(R.string.ui_forget_device)};
        new AlertDialog.Builder(this).setTitle(item.name()).setItems(actions, (d, index) -> {
            if (busy || page != Page.DEVICES) return;
            if (index == 0) renameDevice(item);
            else if (index == 3) confirmForgetDevice(item);
            else run(getString(R.string.ui_my_tvs), () -> store.move(item.id(), index == 1 ? -1 : 1),
                    state -> {
                        registry = state;
                        showDevicesCard();
                        setStatus(getString(R.string.ui_ready));
                    });
        }).setNegativeButton(R.string.ui_cancel, null).show();
    }

    private void showSettings() {
        if (busy || device == null) return;
        rotary.clear();
        page = Page.SETTINGS;
        screen("‹ " + getString(R.string.ui_settings));
        fullButton(device.name() + " · " + device.typeLabel(), () -> settingsGroup(Page.TV));
        fullButton(getString(R.string.controls), () -> settingsGroup(Page.CONTROLS));
        fullButton(getString(R.string.appearance), () -> settingsGroup(Page.APPEARANCE));
        fullButton(getString(R.string.session), () -> settingsGroup(Page.SESSION));
        fullButton(getString(R.string.diagnostics), this::showDebug);
        fullButton(getString(R.string.about), this::about);
    }

    private void about() {
        String version = "";
        try { version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (android.content.pm.PackageManager.NameNotFoundException ignored) {}
        new AlertDialog.Builder(this).setTitle("REmote Watch")
                .setMessage("v" + version + "\nstranno\ngithub.com/stranno/REmote-Watch")
                .setPositiveButton(R.string.ui_close, null).show();
    }

    private void settingsGroup(Page group) {
        if (busy || device == null) return;
        page = group;
        switch (group) {
            case TV -> {
                screen("‹ " + device.name());
                addStatus(statusMessage);
                fullButton(getString(R.string.ui_check_connection), this::checkConnection);
                fullButton(getString(R.string.ui_manage_device), this::showDeviceSettings);
            }
            case CONTROLS -> {
                screen("‹ " + getString(R.string.controls));
                fullButton(getString(R.string.ui_gestures), this::showGestureSettings);
                content.addView(preference(R.string.ui_reverse_crown, "reverse_rotary", false));
                content.addView(preference(R.string.dial_haptics, "haptics", true));
            }
            case APPEARANCE -> {
                screen("‹ " + getString(R.string.appearance));
                fullButton(getString(R.string.accent_color), this::chooseColor);
                content.addView(preference(R.string.dial_animation, "animations", true));
                content.addView(preference(R.string.dial_latency, "latency", false));
            }
            case SESSION -> {
                screen("‹ " + getString(R.string.session));
                addStatus(statusMessage);
                android.widget.Switch ongoing = new android.widget.Switch(this);
                ongoing.setText(R.string.ui_ongoing_activity);
                ongoing.setTextSize(13);
                ongoing.setMinHeight(dp(44));
                ongoing.setChecked(RemoteOngoing.enabled(this) && notificationsAllowed());
                ongoing.setOnClickListener(v -> { toggleOngoing(); settingsGroup(Page.SESSION); });
                content.addView(ongoing);
                fullButton(getString(R.string.ui_ongoing_timeout) + " · " + RemoteOngoing.idleMinutes(this) + " min", this::chooseOngoingTimeout);
                fullButton(getString(R.string.ui_end_session_now), () -> {
                    RemoteOngoing.endSession(this);
                    clearOngoingPlayback();
                    setStatus(getString(R.string.ui_ongoing_session_ended));
                });
            }
            default -> throw new IllegalArgumentException("Unknown settings group");
        }
        fullButton(getString(R.string.ui_back_to_settings), this::showSettings);
    }

    private void chooseColor() {
        LinearLayout palette = new LinearLayout(this);
        palette.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(palette);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.accent_color)
                .setView(scroll).setNegativeButton(R.string.ui_cancel, null).create();
        for (int i = 0; i < COLORS.length; i++) {
            int color = COLORS[i];
            Button sample = new Button(this);
            sample.setAllCaps(false);
            sample.setText((color == accent ? "✓ " : "") + getString(COLOR_NAMES[i]));
            sample.setTextColor(color);
            sample.setOnClickListener(v -> {
                accent = color;
                getPreferences(MODE_PRIVATE).edit().putInt("accent", color).apply();
                dialog.dismiss();
                settingsGroup(Page.APPEARANCE);
            });
            palette.addView(sample);
        }
        dialog.show();
    }

    private void chooseOngoingTimeout() {
        int[] values = OngoingLease.minutes();
        String[] labels = new String[values.length];
        int selected = 0;
        for (int i = 0; i < values.length; i++) {
            labels[i] = values[i] + " min";
            if (values[i] == RemoteOngoing.idleMinutes(this)) selected = i;
        }
        new AlertDialog.Builder(this).setTitle(getString(R.string.ui_remote_idle_timeout))
                .setSingleChoiceItems(labels, selected, (dialog, index) -> {
                    dialog.dismiss();
                    RemoteOngoing.setIdleMinutes(this, values[index]);
                    refreshOngoing(false);
                    settingsGroup(Page.SESSION);
                }).setNegativeButton(getString(R.string.ui_cancel), null).show();
    }

    private void showGestureSettings() {
        if (busy || device == null) return;
        rotary.clear();
        page = Page.GESTURES;
        screen("‹ " + getString(R.string.ui_gestures));
        content.addView(preference(R.string.ui_gestures, "gestures_enabled", true));
        content.addView(label(getString(R.string.ui_on_the_remote), 12, MUTED));
        gestureButton(CardSwipe.Binding.LEFT);
        gestureButton(CardSwipe.Binding.UP);
        gestureButton(CardSwipe.Binding.DOWN);
        content.addView(label(getString(R.string.ui_on_other_cards), 12, MUTED));
        gestureButton(CardSwipe.Binding.CARD_LEFT);
        content.addView(label(getString(R.string.ui_is_reserved_for_wear_os_lists_keep_verti), 11, MUTED));
        fullButton(getString(R.string.ui_back_to_settings), this::showSettings);
    }

    private void gestureButton(CardSwipe.Binding binding) {
        CardSwipe.Destination selected = gestureTarget(binding, false);
        fullButton(binding.symbol + "  " + UiText.destination(this, selected), () -> chooseGestureTarget(binding, selected));
    }

    private void chooseGestureTarget(CardSwipe.Binding binding, CardSwipe.Destination selected) {
        CardSwipe.Destination[] targets = CardSwipe.Destination.values();
        String[] labels = new String[targets.length];
        for (int i = 0; i < targets.length; i++) labels[i] = UiText.destination(this, targets[i]);
        new AlertDialog.Builder(this).setTitle(binding.symbol + " " + getString(R.string.ui_swipe))
                .setSingleChoiceItems(labels, selected.ordinal(), (dialog, index) -> {
                    getPreferences(MODE_PRIVATE).edit()
                            .putString(binding.preferenceKey(), targets[index].name()).apply();
                    dialog.dismiss();
                    showGestureSettings();
                }).setNegativeButton(getString(R.string.ui_cancel), null).show();
    }

    private void showAppsCard() {
        if (busy || device == null) return;
        rotary.clear();
        page = Page.APPS;
        screen("‹ " + getString(R.string.ui_apps));
        addStatus(statusMessage);
        List<AppShortcut> saved = shortcuts.load(device.id());
        for (int i = 0; i < saved.size(); i += 2) {
            LinearLayout pair = row();
            favorite(pair, saved.get(i));
            if (i + 1 < saved.size()) favorite(pair, saved.get(i + 1));
            else pair.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        }
        if (device.kind() == DeviceStore.Kind.FIRE_TV)
            fullButton(getString(R.string.ui_browse_installed_apps), this::browseApps);
        else {
            android.widget.Switch route = new android.widget.Switch(this);
            route.setText(R.string.ui_ids_via_relay);
            route.setChecked(relayIdLaunch(device));
            route.setMinHeight(dp(44));
            route.setEnabled(!busy);
            route.setOnClickListener(v -> {
                route.setChecked(relayIdLaunch(device));
                if (!busy) toggleRelayIdLaunch();
            });
            content.addView(route);
        }
        fullButton(device.kind() == DeviceStore.Kind.GOOGLE_TV ? getString(R.string.ui_pin_id_link) : getString(R.string.ui_pin_app_by_id), this::addShortcut);
        if (!saved.isEmpty()) fullButton(getString(R.string.ui_manage_pinned_apps), this::manageShortcuts);
    }

    private void favorite(LinearLayout pair, AppShortcut app) {
        Button tile = button(app.label(), getString(R.string.ui_launch) + " " + app.label()
                + " · " + getString(R.string.hold_edit), false, () -> launchShortcut(app));
        tile.setTextSize(12);
        tile.setMaxLines(2);
        tile.setEllipsize(TextUtils.TruncateAt.END);
        tile.setPadding(dp(3), dp(6), dp(3), dp(4));
        tile.setCompoundDrawables(null, new io.github.remotewatch.ui.AppBadge(app, dp(23), accent), null, null);
        tile.setCompoundDrawablePadding(dp(2));
        tile.setOnLongClickListener(v -> { editFavorite(app); return true; });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(69), 1f);
        lp.setMargins(dp(2), dp(3), dp(2), dp(3));
        pair.addView(tile, lp);
    }

    private void editFavorite(AppShortcut app) {
        DeviceStore.Device owner = device;
        if (owner == null || busy) return;
        String[] actions = {getString(R.string.edit_favorite), getString(R.string.move_up),
                getString(R.string.move_down), getString(R.string.ui_unpin)};
        new AlertDialog.Builder(this).setTitle(app.label()).setItems(actions, (d, index) -> {
            if (busy || device != owner) return;
            if (index == 0) enterShortcut(app);
            else if (index == 3) confirmUnpin(app);
            else if (shortcuts.edit(owner.id(), app.target(), app, index == 1 ? -1 : 1)) showAppsCard();
            else setStatus(getString(R.string.ui_could_not_update_remote_retry));
        }).setNegativeButton(R.string.ui_cancel, null).show();
    }

    private void browseApps() {
        if (busy || device == null || device.kind() != DeviceStore.Kind.FIRE_TV) return;
        RemoteBackend target = backend;
        DeviceStore.Device selected = device;
        run(getString(R.string.ui_reading_installed_apps), target::listApps, apps -> {
            if (target != backend || device != selected) return;
            if (apps.isEmpty()) { setStatus(getString(R.string.ui_no_apps_returned_pin_by_id)); return; }
            Set<String> pinned = new HashSet<>();
            for (AppShortcut app : shortcuts.load(selected.id())) pinned.add(app.target());
            String[] labels = new String[apps.size()];
            for (int i = 0; i < apps.size(); i++) {
                AppShortcut app = apps.get(i);
                labels[i] = (pinned.contains(app.target()) ? "★ " : "") + app.label();
            }
            setStatus(getString(R.string.ui_apps) + " · " + apps.size());
            new AlertDialog.Builder(this).setTitle(getString(R.string.ui_select_app_to_pin))
                    .setItems(labels, (dialog, i) -> {
                        if (!busy && device == selected) pinShortcut(apps.get(i));
                    }).setNegativeButton(getString(R.string.ui_cancel), null).show();
        });
    }

    private boolean relayIdLaunch(DeviceStore.Device selected) {
        return selected != null && selected.kind() == DeviceStore.Kind.GOOGLE_TV &&
                getPreferences(MODE_PRIVATE).getBoolean("relay_launch." + selected.id(), false);
    }

    private void toggleRelayIdLaunch() {
        DeviceStore.Device selected = device;
        if (busy || selected == null || selected.kind() != DeviceStore.Kind.GOOGLE_TV) return;
        if (relayIdLaunch(selected)) {
            getPreferences(MODE_PRIVATE).edit().remove("relay_launch." + selected.id()).apply();
            showAppsCard();
            return;
        }
        new AlertDialog.Builder(this).setTitle(getString(R.string.ui_launch_ids_via_relay))
                .setMessage(getString(R.string.ui_requires_relay_0_1_25_or_newer_on_this_t))
                .setNegativeButton(getString(R.string.ui_cancel), null)
                .setPositiveButton(getString(R.string.ui_enable), (dialog, which) -> {
                    if (busy || device != selected) return;
                    getPreferences(MODE_PRIVATE).edit().putBoolean("relay_launch." + selected.id(), true).apply();
                    showAppsCard();
                }).show();
    }

    private void addShortcut() {
        DeviceStore.Device selected = device;
        if (selected == null) return;
        boolean google = selected.kind() == DeviceStore.Kind.GOOGLE_TV;
        List<AppShortcut> presets = new ArrayList<>();
        if (google) {
            // Direct links first: these do not depend on the Play Store ID resolver.
            presets.add(new AppShortcut("Relay · " + getString(R.string.ui_link), "relay://open"));
            presets.add(new AppShortcut("Netflix · " + getString(R.string.ui_link), "netflix://"));
            presets.add(new AppShortcut("YouTube · " + getString(R.string.ui_link), "vnd.youtube://"));
            presets.add(new AppShortcut("Prime Video · " + getString(R.string.ui_link), "https://app.primevideo.com"));
            // Known links from the Home Assistant Android TV Remote integration / guide.
            presets.add(new AppShortcut("Plex · " + getString(R.string.ui_link), "plex://"));
            presets.add(new AppShortcut("Disney+ · " + getString(R.string.ui_link), "https://www.disneyplus.com"));
            presets.add(new AppShortcut("Twitch · " + getString(R.string.ui_link), "twitch://home"));
            presets.add(new AppShortcut("Spotify · " + getString(R.string.ui_link), "spotify://"));
            presets.add(new AppShortcut("Emby · " + getString(R.string.ui_link), "embyatv://tv.emby.embyatv/startapp"));
        }
        presets.add(new AppShortcut(google ? "Relay · ID" : "Relay", "relay.app"));
        presets.add(new AppShortcut(google ? "Kodi · ID" : "Kodi", "org.xbmc.kodi"));
        presets.add(new AppShortcut(google ? "Stremio · ID" : "Stremio", "com.stremio.one"));
        String[] labels = new String[presets.size() + 1];
        labels[0] = google ? getString(R.string.ui_enter_id_or_link) : getString(R.string.ui_enter_package_id);
        for (int i = 0; i < presets.size(); i++) labels[i + 1] = presets.get(i).label();
        new AlertDialog.Builder(this).setTitle(getString(R.string.ui_pin_an_app))
                .setItems(labels, (dialog, i) -> {
                    if (device != selected || busy) return;
                    if (i == 0) enterShortcut(null);
                    else pinShortcut(presets.get(i - 1));
                }).setNegativeButton(getString(R.string.ui_cancel), null).show();
    }

    private void enterShortcut(AppShortcut previous) {
        DeviceStore.Device selected = device;
        if (selected == null) return;
        boolean google = selected.kind() == DeviceStore.Kind.GOOGLE_TV;
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(12), 0, dp(12), 0);
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setHint(getString(R.string.ui_name));
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(48)});
        form.addView(name);
        EditText target = new EditText(this);
        target.setSingleLine(true);
        target.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        target.setHint(google ? getString(R.string.ui_package_id_or_app_link) : getString(R.string.ui_package_id));
        target.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(512)});
        form.addView(target);
        if (previous != null) {
            name.setText(previous.label());
            target.setText(previous.target());
        }
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(previous == null ? R.string.ui_custom_shortcut : R.string.edit_favorite).setView(form)
                .setNegativeButton(getString(R.string.ui_cancel), null).setPositiveButton(previous == null ? R.string.ui_pin : R.string.ui_save, null).create();
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            if (busy || device != selected) { dialog.dismiss(); return; }
            String value = target.getText().toString().trim();
            if (!AppShortcut.validTarget(value, google)) { target.setError(getString(R.string.ui_invalid_app_id_or_link)); return; }
            AppShortcut app = new AppShortcut(name.getText().toString(), value);
            if (previous != null && !shortcuts.edit(selected.id(), previous.target(), app, 0)) {
                target.setError(getString(R.string.favorite_conflict));
                return;
            }
            dialog.dismiss();
            if (previous == null) pinShortcut(app);
            else showAppsCard();
        }));
        dialog.show();
    }

    private void pinShortcut(AppShortcut app) {
        if (busy || device == null || !AppShortcut.validTarget(app.target(),
                device.kind() == DeviceStore.Kind.GOOGLE_TV)) return;
        boolean saved = shortcuts.pin(device.id(), app);
        showAppsCard();
        setStatus(saved ? getString(R.string.ui_pinned) + " · " + app.label() : getString(R.string.ui_maximum_12_pinned_apps));
    }

    private void manageShortcuts() {
        if (device == null) return;
        List<AppShortcut> apps = shortcuts.load(device.id());
        String[] labels = apps.stream().map(AppShortcut::label).toArray(String[]::new);
        new AlertDialog.Builder(this).setTitle(R.string.ui_manage_pinned_apps)
                .setItems(labels, (dialog, i) -> editFavorite(apps.get(i)))
                .setNegativeButton(getString(R.string.ui_cancel), null).show();
    }
    private void confirmUnpin(AppShortcut app) {
        DeviceStore.Device selected = device;
        if (selected == null) return;
        new AlertDialog.Builder(this).setTitle(getString(R.string.ui_unpin) + " " + app.label() + "?")
                .setMessage(getString(R.string.ui_remove_shortcut_from_the_watch_only))
                .setNegativeButton(getString(R.string.ui_cancel), null)
                .setPositiveButton(getString(R.string.ui_unpin), (dialog, i) -> {
                    if (device != selected || busy) return;
                    shortcuts.unpin(selected.id(), app.target());
                    showAppsCard();
                    setStatus(getString(R.string.ui_shortcut_removed));
                }).show();
    }

    private void launchShortcut(AppShortcut app) {
        if (busy || !activityStarted || !interactive || backend == null) return;
        RemoteBackend target = backend;
        String launchTarget = AppShortcut.launchTarget(app.target(),
                target instanceof GoogleTvBackend && relayIdLaunch(device));
        long epoch = visibilityEpoch;
        run(getString(R.string.ui_launching) + " " + app.label() + "…", () -> {
            target.launchApp(launchTarget, () -> epoch == visibilityEpoch);
            Diagnostics.event("APP_LAUNCH", "SENT", -1);
            return true;
        }, ignored -> setStatus(target instanceof GoogleTvBackend
                ? getString(R.string.ui_sent_check_tv_no_launch_ack) : getString(R.string.ui_launch_request_sent)));
    }

    private void showDeviceSettings() {
        if (busy || device == null) return;
        DeviceStore.Device selected = device;
        new AlertDialog.Builder(this).setTitle(selected.name())
                .setItems(new String[]{getString(R.string.ui_rename_device), getString(R.string.ui_change_ip), getString(R.string.ui_re_pair_this_tv), getString(R.string.ui_forget_device)},
                        (dialog, i) -> {
                            if (busy || device != selected) return;
                            switch (i) {
                                case 0 -> renameDevice(selected);
                                case 1 -> askIp(selected.kind(), selected.name(), true);
                                case 2 -> pairAtIp(selected.kind(), selected.ip(), selected.name());
                                case 3 -> confirmForgetDevice(selected);
                            }
                        })
                .setNegativeButton(getString(R.string.ui_back), (dialog, which) -> showSettings()).show();
    }

    private void confirmForgetDevice(DeviceStore.Device selected) {
        new AlertDialog.Builder(this).setTitle(getString(R.string.ui_forget) + " " + selected.name() + "?")
                .setMessage(getString(R.string.ui_remove_only_this_watch_s_saved_pairing_o))
                .setNegativeButton(getString(R.string.ui_cancel), null)
                .setPositiveButton(getString(R.string.ui_forget), (dialog, which) -> run(getString(R.string.ui_forgetting_device),
                        () -> store.forget(selected.id()), state -> applyRegistry(state, false))).show();
    }

    private void chooseDevice() {
        List<DeviceStore.Device> choices = registry.devices();
        if (choices.isEmpty()) { addDevice(); return; }
        String[] labels = new String[choices.size() + 1];
        for (int i = 0; i < choices.size(); i++) {
            DeviceStore.Device d = choices.get(i);
            labels[i] = (device != null && device.id().equals(d.id()) ? "● " : "") + d.name() + " · " + d.typeLabel();
        }
        labels[choices.size()] = "+ " + getString(R.string.ui_add_device);
        new AlertDialog.Builder(this).setTitle(getString(R.string.ui_my_tvs)).setItems(labels, (dialog, i) -> {
            if (i == choices.size()) addDevice();
            else selectDevice(choices.get(i));
        }).setNegativeButton(getString(R.string.ui_cancel), null).show();
    }

    private void selectDevice(DeviceStore.Device selected) {
        long epoch = visibilityEpoch;
        run(getString(R.string.ui_selecting_device), () -> store.select(selected.id()), state -> {
            applyRegistry(state, false);
            if (epoch == visibilityEpoch && interactive && activityStarted && device != null)
                checkConnection();
        });
    }

    private void addDevice() {
        new AlertDialog.Builder(this).setTitle(getString(R.string.ui_add_device))
                .setItems(new String[]{getString(R.string.ui_discover_fire_tv), getString(R.string.ui_discover_google_tv), "Fire TV · " + getString(R.string.ui_manual_ip), "Google TV · " + getString(R.string.ui_manual_ip)},
                        (d, i) -> {
                            if (i == 0) discover();
                            else if (i == 1) discoverGoogle();
                            else askIp(i == 2 ? DeviceStore.Kind.FIRE_TV : DeviceStore.Kind.GOOGLE_TV, null, false);
                        }).setNegativeButton(getString(R.string.ui_cancel), null).show();
    }

    private void renameDevice(DeviceStore.Device selected) {
        if (selected == null) return;
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setText(selected.name());
        name.setSelectAllOnFocus(true);
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(50)});
        new AlertDialog.Builder(this).setTitle(getString(R.string.ui_device_name)).setView(name)
                .setNegativeButton(getString(R.string.ui_cancel), null).setPositiveButton(getString(R.string.ui_save), (d, w) -> {
                    DeviceStore.Device renamed = selected.withName(name.getText().toString());
                    run(getString(R.string.ui_saving_name), () -> store.update(renamed), state -> applyRegistry(state, false));
                }).show();
    }

    private void closeGoogleRemote() {
        if (backend instanceof GoogleTvBackend google) google.close();
    }

    private void applyRegistry(DeviceStore.State state, boolean check) {
        for (DeviceStore.Device previous : registry.devices()) {
            if (state.devices().stream().noneMatch(d -> d.id().equals(previous.id()))) {
                boolean relayLaunch = relayIdLaunch(previous);
                getPreferences(MODE_PRIVATE).edit().remove("volume." + previous.id())
                        .remove("relay_launch." + previous.id()).apply();
                capabilityAttempted.remove(previous.id());
                DeviceStore.Device replacement = state.at(previous.kind(), previous.ip());
                if (replacement != null) {
                    if (relayLaunch) getPreferences(MODE_PRIVATE).edit()
                            .putBoolean("relay_launch." + replacement.id(), true).apply();
                    for (AppShortcut app : shortcuts.load(previous.id())) shortcuts.pin(replacement.id(), app);
                }
                shortcuts.forget(previous.id());
                relayClient.forget(previous.id());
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
            clearOngoingPlayback();
            RemoteOngoing.cancel(this);
            showSetup();
            return;
        }
        activate(active);
        // Startup remains passive. Only an explicit selection warms the transport.
        setStatus(getString(R.string.ui_selected_tap_a_key));
        if (check) capabilityAttempted.remove(active.id());
        refreshOngoing(true);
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
        lease.setText(R.string.debug_wifi_lease);
        lease.setTextSize(12);
        lease.setTextColor(Color.WHITE);
        lease.setChecked(debugWifi);
        lease.setEnabled(Diagnostics.enabled());
        panel.addView(preference(R.string.dial_latency, "latency", false));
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
        new AlertDialog.Builder(this).setTitle(R.string.diagnostics)
                .setView(scroll)
                .setNeutralButton(Diagnostics.enabled() ? getString(R.string.ui_disable) : getString(R.string.ui_enable), (d, w) -> {
                    boolean next = !Diagnostics.enabled();
                    if (!next && debugWifi) setDebugWifi(false);
                    Diagnostics.enable(next);
                    getPreferences(MODE_PRIVATE).edit().putBoolean("dbg", next).apply();
                    showDebug();
                })
                .setNegativeButton(getString(R.string.ui_refresh), (d, w) -> showDebug())
                .setPositiveButton(getString(R.string.ui_close), null).show();
    }

    private void discover() {
        run(getString(R.string.ui_discovering_dial_devices), () -> FireTvDiscovery.scan(wifi), candidates -> {
            if (candidates.isEmpty()) {
                setStatus(getString(R.string.ui_no_dial_replies_try_manual_ip));
                return;
            }
            String[] labels = new String[candidates.size()];
            for (int i = 0; i < labels.length; i++) labels[i] = candidates.get(i).label();
            setStatus("DIAL · " + candidates.size());
            new AlertDialog.Builder(this).setTitle(getString(R.string.ui_choose_fire_tv))
                    .setItems(labels, (d, i) -> {
                        String ip = candidates.get(i).ip;
                        DeviceStore.Device previous = registry.at(DeviceStore.Kind.FIRE_TV, ip);
                        if (previous != null) selectDevice(previous);
                        else pairAtIp(DeviceStore.Kind.FIRE_TV, ip, candidates.get(i).name);
                    }).setNegativeButton(getString(R.string.ui_cancel), null).show();
        });
    }

    private void discoverGoogle() {
        run(getString(R.string.ui_discovering_google_tv), () -> GoogleTvDiscovery.scan(getApplicationContext(), wifi), candidates -> {
            if (candidates.isEmpty()) {
                setStatus(getString(R.string.ui_no_google_tv_found_try_manual_ip));
                return;
            }
            String[] labels = new String[candidates.size()];
            for (int i = 0; i < labels.length; i++) labels[i] = candidates.get(i).label();
            new AlertDialog.Builder(this).setTitle(getString(R.string.ui_choose_google_tv)).setItems(labels, (d, i) -> {
                GoogleTvDiscovery.Candidate candidate = candidates.get(i);
                DeviceStore.Device previous = registry.at(DeviceStore.Kind.GOOGLE_TV, candidate.ip());
                if (previous != null) selectDevice(previous);
                else pairAtIp(DeviceStore.Kind.GOOGLE_TV, candidate.ip(), candidate.name());
            }).setNegativeButton(getString(R.string.ui_cancel), null).show();
        });
    }

    private void pairAtIp(DeviceStore.Kind kind, String ip, String name) {
        if (kind == DeviceStore.Kind.GOOGLE_TV) {
            closeGoogleRemote();
            run(getString(R.string.ui_requesting_google_tv_code), () -> GoogleTvPairing.begin(wifi, ip, name), pairing -> {
                if (!activityStarted || !interactive) { worker.execute(pairing::close); setStatus(getString(R.string.ui_pairing_cancelled_reopen_and_retry)); return; }
                askGoogleCode(pairing);
            });
        } else {
            run("Wi-Fi / DIAL / TV TLS…", () -> FireTvBackend.inspect(wifi, ip),
                    fingerprint -> {
                        setStatus(getString(R.string.ui_wi_fi_ready) + " · " + wifi.lastAcquisitionMs() + " ms");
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
        form.addView(label(getString(R.string.ui_enter_the_four_ip_numbers), 12, MUTED));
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
            field.setContentDescription(getString(R.string.ui_ip_address_number) + " " + (i + 1));
            field.setHint(i == 3 ? "100" : "0");
            field.setText(preset[i]);
            fields[i] = field;
            pair.addView(field, new LinearLayout.LayoutParams(0, -2, 1));
        }
        for (int i = 0; i < 3; i++) fields[i].setNextFocusForwardId(fields[i + 1].getId());

        AlertDialog dialog = new AlertDialog.Builder(this).setTitle((kind == DeviceStore.Kind.FIRE_TV ? "Fire TV" : "Google TV") + " IPv4")
                .setView(form).setNegativeButton(getString(R.string.ui_cancel), null)
                .setPositiveButton(getString(R.string.ui_next), null).create();
        dialog.setOnShowListener(v -> {
            Button next = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            next.setOnClickListener(button -> {
                String ip = Protocol.privateIpv4FromOctets(
                        fields[0].getText().toString(), fields[1].getText().toString(),
                        fields[2].getText().toString(), fields[3].getText().toString());
                if (ip == null) {
                    fields[3].setError(getString(R.string.ui_use_four_numbers_0_255_on_a_private_lan));
                    return;
                }
                dialog.dismiss();
                if (edit && device != null) {
                    DeviceStore.Device updated = device.withIp(ip);
                    run(getString(R.string.ui_saving_ip), () -> store.update(updated), state -> applyRegistry(state, false));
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
        new AlertDialog.Builder(this).setTitle(getString(R.string.ui_trust_this_fire_tv))
                .setMessage(ip + "\nSHA-256:\n" + formatted
                        + "\n\n" + getString(R.string.ui_continue_only_on_a_trusted_network_with))
                .setNegativeButton(getString(R.string.ui_cancel), (d, w) -> setStatus(getString(R.string.ui_pairing_cancelled)))
                .setPositiveButton(getString(R.string.ui_request_pin), (d, w) -> run(getString(R.string.ui_requesting_tv_pin), () -> {
                    FireTvBackend.requestPin(wifi, ip, fingerprint);
                    return true;
                }, ignored -> askPin(ip, fingerprint, name))).show();
    }

    private static void protectPairingCode(EditText field) {
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setSaveEnabled(false);
        field.setImeOptions(field.getImeOptions() | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
    }

    private void askPin(String ip, String fingerprint, String name) {
        setStatus(getString(R.string.ui_read_pin_from_your_tv));
        EditText pin = new EditText(this);
        pin.setSingleLine(true);
        // Single-use code displayed on Fire TV. Keep digits masked without requesting an account password.
        pin.setInputType(InputType.TYPE_CLASS_NUMBER);
        pin.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
        protectPairingCode(pin);
        pin.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(4)});
        pin.setHint("0000");
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(getString(R.string.ui_tv_pin))
                .setView(pin).setNegativeButton(getString(R.string.ui_cancel), null)
                .setPositiveButton(getString(R.string.ui_pair), null).create();
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            String value = pin.getText().toString();
            if (!value.matches("[0-9]{4}")) { pin.setError(getString(R.string.ui_four_digits_required)); return; }
            dialog.dismiss();
            run(getString(R.string.ui_verifying_pin), () -> {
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
        setStatus(getString(R.string.ui_read_the_six_character_code_from_your_tv));
        EditText code = new EditText(this);
        protectPairingCode(code);
        code.setSingleLine(true);
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        code.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.AllCaps(),
                new android.text.InputFilter.LengthFilter(6)});
        code.setHint("A1B2C3");
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(getString(R.string.ui_google_tv_code))
                .setView(code).setNegativeButton(getString(R.string.ui_cancel), null).setPositiveButton(getString(R.string.ui_pair), null).create();
        googlePairDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (pendingGooglePair == pairing) cancelGooglePair(getString(R.string.ui_pairing_cancelled));
        });
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            String value = code.getText().toString().trim();
            if (!value.matches("[0-9A-Fa-f]{6}")) { code.setError(getString(R.string.ui_six_hexadecimal_characters_required)); return; }
            pendingGooglePair = null;
            googlePairDialog = null;
            idleHandler.removeCallbacks(googlePairExpiry);
            dialog.dismiss();
            run(getString(R.string.ui_verifying_tv_code), () -> {
                try (GoogleTvPairing attempt = pairing) {
                    DeviceStore.Device paired = attempt.finish(value);
                    DeviceStore.Device old = store.load().at(paired.kind(), paired.ip());
                    boolean transfer = paired.sameIdentity(old) && relayClient.paired(old.id());
                    if (transfer) {
                        try { relayClient.transfer(old.id(), paired.id()); }
                        catch (Exception unavailable) {
                            // A damaged optional Relay record must not block TV recovery.
                            relayClient.forget(paired.id());
                            Diagnostics.event("RELAY", "TRANSFER_FAILED", -1);
                        }
                    }
                    DeviceStore.State state;
                    try { state = store.save(paired); }
                    catch (Exception failure) {
                        if (transfer) relayClient.forget(paired.id());
                        throw failure;
                    }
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
        resetRotary();
        closeGoogleRemote();
        if (device == null || !device.id().equals(paired.id()) || !device.ip().equals(paired.ip())) {
            clearOngoingPlayback();
            ongoingLease.touch(SystemClock.elapsedRealtime());
        }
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
            if (page == Page.REMOTE) showRemote();
            else if (page == Page.MEDIA) showMediaCard();
        }
    }

    private void checkConnection() {
        RemoteBackend target = backend;
        DeviceStore.Device selected = device;
        if (target == null || selected == null) return;
        run(getString(R.string.ui_checking_connection), target::capabilities, result -> {
            if (target != backend) return;
            capabilityAttempted.add(selected.id());
            rememberCapabilities(result);
            setStatus(getString(R.string.ui_connected) + " · " + selected.ip());
        });
    }

    private void send(RemoteKey key) {
        if (busy || !activityStarted || !interactive || backend == null || !keys.contains(key)) return;
        rotary.clear();
        RemoteBackend target = backend;
        long tapped = Diagnostics.now();
        boolean warm = wifi.hasLease();
        long epoch = visibilityEpoch;
        run(getString(R.string.ui_sending), () -> {
            long start = Diagnostics.now();
            boolean ok = false;
            long elapsed;
            try {
                target.press(key, () -> epoch == visibilityEpoch);
                ok = true;
                elapsed = Diagnostics.now() - start;
            } finally {
                Diagnostics.command(target instanceof GoogleTvBackend, key, ok, Diagnostics.now() - start);
            }
            return elapsed;
        }, elapsed -> {
            if (target != backend) return;
            Diagnostics.input(target instanceof GoogleTvBackend ? "GTV" : "FIRE", warm, Diagnostics.now() - tapped);
            String sent = getString(target instanceof GoogleTvBackend ? R.string.ui_socket_sent : R.string.ui_sent);
            setStatus(option("latency", false) ? sent + " · " + elapsed + " ms" : sent);
        });
    }

    private boolean rotaryPage() { return page == Page.REMOTE || page == Page.MEDIA || page == Page.RELAY; }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (event.getActionMasked() != MotionEvent.ACTION_SCROLL
                || !event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)
                || !rotaryPage() || !hasWindowFocus() || device == null)
            return super.dispatchGenericMotionEvent(event);
        if (!activityStarted || !interactive || (busy && !rotaryInFlight)) return true;
        ongoingInteraction();
        long now = Diagnostics.now();
        if (now - lastRotaryAt > ROTARY_PENDING_MS) rotary.clear();
        lastRotaryAt = now;
        float delta = event.getAxisValue(MotionEvent.AXIS_SCROLL);
        // Rotary scroll-down is normally a negative axis delta (clockwise).
        if (!getPreferences(MODE_PRIVATE).getBoolean("reverse_rotary", false)) delta = -delta;
        rotary.add(delta);
        drainRotary();
        return true;
    }

    private record VolumeResult(boolean sent, Set<RemoteKey> learned) {}

    private void drainRotary() {
        if (busy || !activityStarted || !interactive || !rotaryPage() || backend == null || device == null || !hasWindowFocus()) {
            if (!busy) rotary.clear();
            return;
        }
        if (Diagnostics.now() - lastRotaryAt > ROTARY_PENDING_MS) { rotary.clear(); return; }
        int step = rotary.take();
        if (step == 0) return;
        RemoteKey key = step > 0 ? RemoteKey.VOLUME_UP : RemoteKey.VOLUME_DOWN;
        boolean probe = !keys.contains(key);
        if (probe && getPreferences(MODE_PRIVATE).contains("volume." + device.id())) {
            rotary.clear();
            setStatus(getString(R.string.ui_tv_volume_unsupported));
            return;
        }
        RemoteBackend target = backend;
        long epoch = visibilityEpoch;
        rotaryInFlight = true;
        run(step > 0 ? getString(R.string.ui_volume) + " +" : getString(R.string.ui_volume) + " −", () -> {
            if (epoch != visibilityEpoch) throw new java.io.IOException("Screen inactive.");
            Set<RemoteKey> learned = probe ? target.capabilities() : null;
            if (learned != null && !learned.contains(key)) return new VolumeResult(false, learned);
            if (epoch != visibilityEpoch) throw new java.io.IOException("Screen inactive.");
            long start = Diagnostics.now();
            boolean ok = false;
            try {
                target.press(key, () -> epoch == visibilityEpoch);
                ok = true;
                return new VolumeResult(true, learned);
            } finally {
                Diagnostics.command(target instanceof GoogleTvBackend, key, ok, Diagnostics.now() - start);
            }
        }, result -> {
            rotaryInFlight = false;
            if (target != backend) { rotary.clear(); return; }
            rememberCapabilities(result.learned());
            if (!result.sent()) {
                rotary.clear();
                setStatus(getString(R.string.ui_tv_volume_unsupported));
                return;
            }
            setStatus(step > 0 ? getString(R.string.ui_volume) + " +" : getString(R.string.ui_volume) + " −");
            drainRotary();
        });
    }

    private void resetRotary() { rotary.clear(); rotaryInFlight = false; }

    private void setBusy(boolean value) {
        busy = value;
        if (value) operationFailed = false;
        updateDialStatus();
        if (dial != null) dial.setEnabled(!value);
        for (Button button : buttons) button.setEnabled(!value);
        if (page == Page.RELAY && !value) renderRelayCard();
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
                            resetRotary();
                            setStatus(getString(R.string.ui_ready_try_again));
                        }
                    } catch (RuntimeException error) {
                        resetRotary();
                        Diagnostics.failure("UI_CALLBACK", error, started);
                        setStatus(getString(R.string.ui_could_not_update_remote_retry));
                    } finally {
                        scheduleIdleRelease();
                    }
                });
            } catch (Exception e) {
                Diagnostics.failure("OPERATION", e, started);
                // Deliberately do not log server responses, tokens, PINs or addresses.
                String error = e instanceof SSLHandshakeException
                        ? getString(R.string.ui_tls_failed_check_certificate_ip)
                        : e instanceof java.net.SocketTimeoutException
                        ? getString(R.string.ui_timeout_wake_tv_and_check_wi_fi)
                        : e instanceof java.net.ConnectException
                        ? getString(R.string.ui_tv_unreachable_check_ip_wi_fi)
                        : UiText.failure(this, e);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    setBusy(false);
                    resetRotary();
                    operationFailed = epoch == visibilityEpoch;
                    setStatus(epoch == visibilityEpoch ? error : getString(R.string.ui_ready_try_again));
                    if (e instanceof GoogleTvBackend.StartupTlsFailure && epoch == visibilityEpoch
                            && activityStarted && interactive && device != null && device.kind() == DeviceStore.Kind.GOOGLE_TV) {
                        DeviceStore.Device tv = device;
                        new AlertDialog.Builder(this).setTitle(getString(R.string.ui_session_closed))
                                .setMessage(getString(R.string.ui_google_tv_may_no_longer_recognize_this_w))
                                .setNegativeButton(getString(R.string.ui_cancel), null)
                                .setPositiveButton(getString(R.string.ui_re_pair_this_tv), (d, i) -> {
                                    if (device == tv && epoch == visibilityEpoch && interactive && !busy)
                                        pairAtIp(tv.kind(), tv.ip(), tv.name());
                                }).show();
                    }
                    scheduleIdleRelease();
                });
            }
        });
    }

    private boolean canReleaseIdleWifi() {
        return activityStarted && interactive && !busy && !relayInFlight && !debugWifi && pendingGooglePair == null;
    }

    private void scheduleIdleRelease() {
        idleHandler.removeCallbacks(wifiIdleRelease);
        if (canReleaseIdleWifi() && wifi.hasLease()) idleHandler.postDelayed(wifiIdleRelease, WIFI_IDLE_MS);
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
            if (page == Page.RELAY && relayClient != null) scheduleRelayPoll(0);
        } else {
            suspendNetwork();
        }
    }

    private void suspendNetwork() {
        stopRelayCard();
        resetRotary();
        idleHandler.removeCallbacks(wifiIdleRelease);
        cancelGooglePair(getString(R.string.ui_pairing_cancelled_reopen_and_retry));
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

    @Override public void onUserInteraction() {
        super.onUserInteraction();
        ongoingInteraction();
    }

    private void ongoingInteraction() {
        if (!activityStarted || !interactive || !relayResumed) return;
        long now = SystemClock.elapsedRealtime();
        // An expired session must not revive an old paused state on the first new touch.
        if (ongoingSnapshot != null && ongoingLease.timeout(now, RemoteOngoing.idleMinutes(this)) == 0)
            clearOngoingPlayback();
        ongoingLease.touch(now);
        boolean ended = RemoteOngoing.sessionEnded(this);
        if (ended) {
            // An explicit new input starts a new session, never a playback poll.
            clearOngoingPlayback();
            RemoteOngoing.beginSession(this);
        }
        // Avoid notification churn during a burst of touches/crown steps.
        if (ended || ongoingPublishedAt < 0 || now - ongoingPublishedAt >= 2000) refreshOngoing(false);
    }

    private void clearOngoingPlayback() {
        ongoingSnapshot = null;
        ongoingLease.clearPlayback();
    }

    private void refreshOngoing(boolean mayAsk) {
        if (device == null || !RemoteOngoing.enabled(this)) {
            RemoteOngoing.cancel(this);
        } else if (!activityStarted || !interactive || !relayResumed || RemoteOngoing.sessionEnded(this)) {
            return;
        } else if (notificationsAllowed()) {
            long now = SystemClock.elapsedRealtime();
            long timeout = ongoingLease.timeout(now, RemoteOngoing.idleMinutes(this));
            long remaining = ongoingLease.playbackRemaining(now);
            PlaybackWire.Snapshot snapshot = ongoingSnapshot;
            if (snapshot != null && snapshot.state == PlaybackWire.State.PLAYING && remaining < 0)
                snapshot = null;
            RemoteOngoing.publish(this, device.name(), snapshot, remaining, timeout);
            ongoingPublishedAt = now;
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
        if (!RemoteOngoing.enabled(this)) setStatus(getString(R.string.ui_ongoing_activity_stopped));
        else if (notificationsAllowed()) setStatus(getString(R.string.ui_ongoing_activity_enabled));
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQUEST_NOTIFICATIONS) {
            refreshOngoing(false);
            if (!notificationsAllowed()) setStatus(getString(R.string.ui_allow_notifications_to_keep_the_remote_o));
            if (page == Page.SESSION && !busy) settingsGroup(Page.SESSION);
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
    }

    @Override protected void onResume() {
        super.onResume();
        relayResumed = true;
        updateInteractive(isScreenInteractive());
        if (device != null) refreshOngoing(true);
        if (page == Page.RELAY && relaySnapshot == null) scheduleRelayPoll(0);
    }

    @Override protected void onPause() {
        relayResumed = false;
        if (page == Page.RELAY) { stopRelayCard(); renderRelayCard(); }
        super.onPause();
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
        if (isFinishing()) RemoteOngoing.cancel(this);
        stopRelayCard();
        cancelGooglePair(getString(R.string.ui_pairing_cancelled));
        closeGoogleRemote();
        idleHandler.removeCallbacks(wifiIdleRelease);
        idleHandler.removeCallbacks(debugWifiExpiry);
        wifi.stop();
        worker.shutdown(); // in-flight discrete request may finish; no key is held.
        super.onDestroy();
    }
}
