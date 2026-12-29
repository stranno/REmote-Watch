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
import android.os.SystemClock;
import android.widget.ProgressBar;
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
    private static final int BG = Color.rgb(16, 18, 22);
    private static final int PANEL = Color.rgb(37, 45, 54);
    private static final int ACCENT = Color.rgb(120, 216, 197);
    private static final int MUTED = Color.rgb(167, 181, 190);
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayList<Button> buttons = new ArrayList<>();
    private boolean busy;
    private LinearLayout content;
    private TextView status;
    private String statusMessage = "Ready";
    private RemoteDial dial;
    private enum Page { SETUP, REMOTE, CARDS, MEDIA, APPS, DEVICES, SETTINGS, GESTURES, RELAY }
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
    private ProgressBar relayProgress;
    private Button relayToggle, relayChapters, relayRefresh;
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
        RemoteOngoing.beginSession(this);
        ongoingLease.touch(SystemClock.elapsedRealtime());
        store = new DeviceStore(getApplicationContext());
        shortcuts = new ShortcutStore(getApplicationContext());
        wifi = new WifiSession(getApplicationContext());
        relayClient = new RelayPlaybackClient(getApplicationContext(), wifi);
        showSetup();
        run("Loading pairing…", store::load, saved -> {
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
            host.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
            setContentView(host);
        }
        TextView heading = label(title, 14, ACCENT);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        content.addView(heading, new LinearLayout.LayoutParams(-1, -2));
        if (page != Page.SETUP) {
            heading.setMinHeight(dp(page == Page.CARDS ? 28 : 34));
            heading.setContentDescription(title + " · Return to remote");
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
            if (page == Page.REMOTE) status.setContentDescription(text + " · Show status");
        }
    }

    private String compactStatus(String value) {
        if (value.startsWith("Selected")) return "Ready";
        if (value.startsWith("Socket sent · ")) return value.substring("Socket sent · ".length());
        if (value.startsWith("Sent · ")) return value.substring("Sent · ".length());
        if (value.startsWith("Connected")) return "Connected";
        if (value.startsWith("Sending")) return "Sending…";
        return value;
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
        page = Page.SETUP;
        screen("REmote Watch");
        addStatus("Choose a device or pair a TV.");
        fullButton("My devices (" + registry.devices().size() + ")", this::chooseDevice);
        fullButton("Add device", this::addDevice);
        fullButton("DBG", this::showDebug);
    }

    private void showRemote() {
        if (device == null || backend == null) { showSetup(); return; }
        stopRelayCard();
        page = Page.REMOTE;
        buttons.clear();
        content = null;
        CardHost host = cardHost(true);
        host.setBackgroundColor(BG);
        dial = new RemoteDial(this, keys, this::send, this::showCards);
        dial.setEnabled(!busy);
        host.addView(dial, new FrameLayout.LayoutParams(-1, -1));

        // Two compact overlays at the extreme north/south, leaving the full ring interactive.
        int width = Math.min(getResources().getDisplayMetrics().widthPixels,
                getResources().getDisplayMetrics().heightPixels) * 55 / 100;
        TextView heading = label(device.name() + " ▾", 12, ACCENT);
        heading.setSingleLine(true);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        heading.setPadding(dp(3), 0, dp(3), 0);
        heading.setBackground(surface(BG, 12));
        heading.setContentDescription(device.name() + " · My devices");
        heading.setOnClickListener(v -> { if (!busy) showDevicesCard(); });
        FrameLayout.LayoutParams top = new FrameLayout.LayoutParams(width, dp(22), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        top.topMargin = dp(4);
        host.addView(heading, top);

        status = label(compactStatus(statusMessage), 10, MUTED);
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setPadding(dp(3), 0, dp(3), 0);
        status.setBackground(surface(BG, 12));
        status.setContentDescription(statusMessage + " · Show status");
        status.setOnClickListener(v -> { if (!busy) showLastStatus(); });
        FrameLayout.LayoutParams bottom = new FrameLayout.LayoutParams(width, dp(22), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        bottom.bottomMargin = dp(4);
        host.addView(status, bottom);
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
        new AlertDialog.Builder(this).setTitle("Status").setMessage(statusMessage)
                .setPositiveButton("Close", null).show();
    }

    /** The prominent grid sector remains available even with every gesture disabled. */
    private void showCards() {
        if (busy || device == null) return;
        rotary.clear();
        page = Page.CARDS;
        screen("‹ Cards");
        LinearLayout first = row();
        cardButton(first, "Media", this::showMediaCard);
        cardButton(first, "Apps", this::showAppsCard);
        LinearLayout second = row();
        cardButton(second, "My TVs", this::showDevicesCard);
        cardButton(second, "Settings", this::showSettings);
        LinearLayout third = row();
        cardButton(third, "Relay playback", this::showRelayCard);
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
        content.addView(label("Time remaining", 11, MUTED));
        relayLeft = label("—", 29, ACCENT);
        relayLeft.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        content.addView(relayLeft, new LinearLayout.LayoutParams(-1, -2));
        relayEnd = label(getString(R.string.relay_end_unknown), 13, Color.WHITE);
        content.addView(relayEnd, new LinearLayout.LayoutParams(-1, -2));
        relayProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        relayProgress.setMax(1000);
        relayProgress.setProgressTintList(ColorStateList.valueOf(ACCENT));
        LinearLayout.LayoutParams bar = new LinearLayout.LayoutParams(-1, dp(7));
        bar.setMargins(dp(10), dp(6), dp(10), dp(2));
        content.addView(relayProgress, bar);
        relayPosition = label("— / —", 11, MUTED);
        content.addView(relayPosition, new LinearLayout.LayoutParams(-1, -2));
        addStatus("");
        LinearLayout controls = row();
        relayToggle = button("Play", "Play or pause Relay", true, this::toggleRelayPlayback);
        controls.addView(relayToggle, new LinearLayout.LayoutParams(0, dp(44), 1f));
        relayRefresh = button("↻", "Refresh Relay playback", false, () -> relayRequest("STATE", null, -1));
        LinearLayout.LayoutParams refresh = new LinearLayout.LayoutParams(dp(42), dp(44));
        refresh.setMargins(dp(4), 0, 0, 0);
        controls.addView(relayRefresh, refresh);
        fullButton("Chapters", this::showRelayChapters);
        relayChapters = buttons.get(buttons.size() - 1);
        fullButton(paired ? "Re-pair watch" : "Pair watch", this::pairRelay);
        if (paired) fullButton("Forget Relay", this::forgetRelay);
        relayNotice = paired ? "Start Relay playback" : "Pair in Relay settings first";
        renderRelayCard();
        if (paired && relayCardActive()) scheduleRelayPoll(0);
    }

    private static String playbackTime(long ms) {
        if (ms < 0) return "—";
        long seconds = ms / 1000;
        return String.format(java.util.Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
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
            relayProgress.setProgress(0);
        } else {
            long remaining = value.remaining(age);
            long position = value.estimate(age);
            String left = playbackTime(remaining);
            relayLeft.setText(!fresh && remaining >= 0 ? getString(R.string.relay_remaining_approx, left) : left);
            String now = android.text.format.DateFormat.getTimeFormat(this).format(new java.util.Date());
            String end = remaining >= 0 && value.state == PlaybackWire.State.PLAYING && fresh
                    ? "≈ " + android.text.format.DateFormat.getTimeFormat(this)
                    .format(new java.util.Date(System.currentTimeMillis() + remaining)) : "—";
            relayEnd.setText(getString(R.string.relay_clocks, now, end));
            relayPosition.setText(getString(R.string.relay_progress, playbackTime(position), playbackTime(value.durationMs)));
            relayProgress.setProgress(value.durationMs > 0 ? (int)Math.min(1000,
                    position * 1000 / value.durationMs) : 0);
        }
        if (status != null) status.setText(!relayNotice.isEmpty() ? relayNotice : !fresh ? "Snapshot stale · refresh" :
                value.state.name() + " · " + (age / 1000) + " s ago");
        relayToggle.setText(value != null && value.playWhenReady ? "Pause" : "Play");
        relayToggle.setContentDescription(relayToggle.getText() + " Relay");
        relayToggle.setEnabled(fresh && !relayInFlight && !busy);
        int count = value == null ? 0 : value.chapters().length;
        relayChapters.setText(count == 0 ? "Chapters · —" : "Chapters (" + count + ")");
        relayChapters.setContentDescription(relayChapters.getText());
        relayChapters.setEnabled(fresh && count > 0 && value.seekable && !relayInFlight && !busy);
        relayRefresh.setEnabled(paired && !relayInFlight && !busy);
    }

    private void scheduleRelayPoll(long delay) {
        idleHandler.removeCallbacks(relayPoll);
        if (relayCardActive() && relayClient.paired(device.id())) idleHandler.postDelayed(relayPoll, delay);
    }

    private void relayRequest(String verb, String session, long chapter) {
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
        relayNotice = "STATE".equals(verb) && relaySnapshot != null ? "" : "Connecting to Relay…";
        renderRelayCard();
        worker.execute(() -> {
            long started = Diagnostics.now();
            PlaybackWire.Snapshot result = null;
            String errorText = null;
            try {
                if (generation != relayGeneration || epoch != visibilityEpoch) throw new java.io.IOException("Inactive");
                result = relayClient.request(selected.id(), selected.ip(), verb, session, chapter,
                        () -> generation == relayGeneration && epoch == visibilityEpoch);
                Diagnostics.event("RELAY_PLAYBACK", verb + "_OK", Diagnostics.now() - started);
            } catch (Exception error) {
                Diagnostics.failure("RELAY_PLAYBACK", error, started);
                if (error instanceof javax.net.ssl.SSLHandshakeException) errorText = "TLS changed · re-pair Relay";
                else if (error instanceof java.net.ConnectException) errorText = "Start playback · tap refresh";
                else if (error instanceof java.io.IOException && error.getMessage() != null &&
                        error.getMessage().startsWith("Relay: ")) errorText = error.getMessage();
                else errorText = "Relay unreachable · refresh";
            }
            PlaybackWire.Snapshot snapshot = result;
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
                if (snapshot != null) {
                    relaySnapshot = snapshot;
                    relayReceivedAt = SystemClock.elapsedRealtime();
                    ongoingSnapshot = snapshot;
                    ongoingLease.observe(relayReceivedAt, snapshot.state == PlaybackWire.State.PLAYING,
                            snapshot.remaining(0));
                    refreshOngoing(false);
                    idleHandler.removeCallbacks(relayTick);
                    idleHandler.post(relayTick);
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
            labels[i] = (i + 1) + " · " + playbackTime(chapters[i]);
            if (chapters[i] <= position) current = i;
        }
        idleHandler.removeCallbacks(relayPoll);
        AlertDialog chaptersDialog = new AlertDialog.Builder(this).setTitle("Chapters")
                .setSingleChoiceItems(labels, current, (dialog, i) -> {
                    dialog.dismiss();
                    PlaybackWire.Snapshot latest = relaySnapshot;
                    if (latest != null && latest.session.equals(value.session) && latest.seekable &&
                            latest.hasChapter(chapters[i]) && relayAge() <= PlaybackWire.MAX_ESTIMATE_MS)
                        relayRequest("CHAPTER", value.session, chapters[i]);
                }).setNegativeButton("Cancel", null).create();
        chaptersDialog.setOnDismissListener(d -> {
            if (!relayInFlight && relaySnapshot != null) scheduleRelayPoll(RELAY_POLL_MS);
        });
        chaptersDialog.show();
    }

    private void pairRelay() {
        if (busy || relayInFlight || device == null || !relayCardActive()) return;
        DeviceStore.Device selected = device;
        stopRelayCard();
        new AlertDialog.Builder(this).setTitle("Pair Relay")
                .setMessage("On the TV: Relay → General settings → Watch playback → Pair watch. Leave its PIN screen open.")
                .setNegativeButton("Cancel", (d, w) -> scheduleRelayPoll(0))
                .setPositiveButton("Connect", (d, w) -> {
                    if (!relayCardActive() || device != selected) return;
                    run("Reading Relay fingerprint…", () -> relayClient.inspect(selected.ip()), fingerprint ->
                            confirmRelayPair(selected, fingerprint));
                }).show();
    }

    private void confirmRelayPair(DeviceStore.Device selected, String fingerprint) {
        if (!relayCardActive() || device != selected) return;
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(8), dp(4), dp(8), dp(4));
        form.addView(label("Compare with TV:\n" + PlaybackWire.fingerprintDisplay(fingerprint), 13, ACCENT));
        EditText code = new EditText(this);
        protectPairingCode(code);
        code.setSingleLine(true); code.setHint("TV PIN");
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
        code.setFilters(new android.text.InputFilter[]{ new android.text.InputFilter.LengthFilter(6) });
        form.addView(code);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Match fingerprint?")
                .setView(form).setNegativeButton("Cancel", null).setPositiveButton("Match & pair", null).create();
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            String pin = code.getText().toString();
            if (!PlaybackWire.isPin(pin)) { code.setError("Six digits"); return; }
            if (!relayCardActive() || device != selected) { dialog.dismiss(); return; }
            dialog.dismiss();
            run("Pairing Relay…", () -> { relayClient.pair(selected.id(), selected.ip(), fingerprint, pin); return true; },
                    ignored -> {
                        clearOngoingPlayback();
                        refreshOngoing(false);
                        showRelayCard();
                        relayNotice = "Paired · start playback";
                        idleHandler.removeCallbacks(relayPoll);
                        renderRelayCard();
                    });
        }));
        dialog.show();
    }

    private void forgetRelay() {
        if (device == null || busy || relayInFlight) return;
        DeviceStore.Device selected = device;
        new AlertDialog.Builder(this).setTitle("Forget Relay pairing?")
                .setMessage("You can also revoke access in Relay on the TV.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Forget", (dialog, which) -> {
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
        screen("‹ Media");
        addStatus(statusMessage);
        LinearLayout transport = row();
        key(transport, "⏯", "Play or pause", RemoteKey.PLAY_PAUSE, true);
        key(transport, "☰", "TV options", RemoteKey.MENU, false);
        LinearLayout nav = row();
        key(nav, "↶", "Back", RemoteKey.BACK, false);
        key(nav, "⌂", "Home", RemoteKey.HOME, false);
        if (keys.contains(RemoteKey.VOLUME_UP)) {
            LinearLayout volume = row();
            key(volume, "−", "Volume down", RemoteKey.VOLUME_DOWN, false);
            key(volume, "♪", "Mute", RemoteKey.MUTE, false);
            key(volume, "+", "Volume up", RemoteKey.VOLUME_UP, false);
        } else {
            fullButton("Check volume support", this::checkConnection);
        }
    }

    private void showDevicesCard() {
        if (busy || device == null) return;
        rotary.clear();
        page = Page.DEVICES;
        screen("‹ My devices");
        for (DeviceStore.Device item : registry.devices()) {
            fullButton((device.id().equals(item.id()) ? "● " : "") + item.name(),
                    () -> selectDevice(item));
        }
        fullButton("+ Add device", this::addDevice);
        addStatus(statusMessage);
    }

    /** Settings are separate from the remote; opening a card never requests Wi-Fi. */
    private void showSettings() {
        if (busy || device == null) return;
        rotary.clear();
        page = Page.SETTINGS;
        screen("‹ Settings");
        addStatus(statusMessage);
        fullButton("Check connection", this::checkConnection);
        fullButton("Manage device", this::showDeviceSettings);
        String ongoing = RemoteOngoing.enabled(this) && notificationsAllowed()
                ? "Ongoing activity · On" : "Ongoing activity · Off";
        fullButton(ongoing, () -> { toggleOngoing(); showSettings(); });
        fullButton("Ongoing timeout · " + RemoteOngoing.idleMinutes(this) + " min", this::chooseOngoingTimeout);
        fullButton("End session now", () -> {
            RemoteOngoing.endSession(this);
            clearOngoingPlayback();
            setStatus("Ongoing session ended");
            showSettings();
        });
        boolean reversed = getPreferences(MODE_PRIVATE).getBoolean("reverse_rotary", false);
        fullButton(reversed ? "Reverse crown · On" : "Reverse crown · Off", () -> {
            getPreferences(MODE_PRIVATE).edit().putBoolean("reverse_rotary", !reversed).apply();
            rotary.clear();
            showSettings();
        });
        fullButton("Gestures", this::showGestureSettings);
        fullButton("DBG", this::showDebug);
    }

    private void chooseOngoingTimeout() {
        int[] values = OngoingLease.minutes();
        String[] labels = new String[values.length];
        int selected = 0;
        for (int i = 0; i < values.length; i++) {
            labels[i] = values[i] + " min";
            if (values[i] == RemoteOngoing.idleMinutes(this)) selected = i;
        }
        new AlertDialog.Builder(this).setTitle("Remote · idle timeout")
                .setSingleChoiceItems(labels, selected, (dialog, index) -> {
                    dialog.dismiss();
                    RemoteOngoing.setIdleMinutes(this, values[index]);
                    refreshOngoing(false);
                    showSettings();
                }).setNegativeButton("Cancel", null).show();
    }

    private void showGestureSettings() {
        if (busy || device == null) return;
        rotary.clear();
        page = Page.GESTURES;
        screen("‹ Gestures");
        boolean enabled = gesturesEnabled();
        fullButton(enabled ? "Gestures · On" : "Gestures · Off", () -> {
            getPreferences(MODE_PRIVATE).edit().putBoolean("gestures_enabled", !enabled).apply();
            showGestureSettings();
        });
        content.addView(label("On the remote", 12, MUTED));
        gestureButton(CardSwipe.Binding.LEFT);
        gestureButton(CardSwipe.Binding.UP);
        gestureButton(CardSwipe.Binding.DOWN);
        content.addView(label("On other cards", 12, MUTED));
        gestureButton(CardSwipe.Binding.CARD_LEFT);
        content.addView(label("→ is reserved for Wear OS. Lists keep vertical scrolling.", 11, MUTED));
        fullButton("Back to settings", this::showSettings);
    }

    private void gestureButton(CardSwipe.Binding binding) {
        CardSwipe.Destination selected = gestureTarget(binding, false);
        fullButton(binding.symbol + "  " + selected.label, () -> chooseGestureTarget(binding, selected));
    }

    private void chooseGestureTarget(CardSwipe.Binding binding, CardSwipe.Destination selected) {
        CardSwipe.Destination[] targets = CardSwipe.Destination.values();
        String[] labels = new String[targets.length];
        for (int i = 0; i < targets.length; i++) labels[i] = targets[i].label;
        new AlertDialog.Builder(this).setTitle(binding.symbol + " Swipe")
                .setSingleChoiceItems(labels, selected.ordinal(), (dialog, index) -> {
                    getPreferences(MODE_PRIVATE).edit()
                            .putString(binding.preferenceKey(), targets[index].name()).apply();
                    dialog.dismiss();
                    showGestureSettings();
                }).setNegativeButton("Cancel", null).show();
    }

    private void showAppsCard() {
        if (busy || device == null) return;
        rotary.clear();
        page = Page.APPS;
        screen("‹ Apps");
        addStatus(statusMessage);
        List<AppShortcut> saved = shortcuts.load(device.id());
        for (AppShortcut app : saved) {
            fullButton(app.label(), () -> launchShortcut(app));
            Button button = buttons.get(buttons.size() - 1);
            button.setOnLongClickListener(v -> {
                if (!busy && device != null) confirmUnpin(app);
                return true;
            });
            button.setContentDescription("Launch " + app.label() + " · long press to unpin");
        }
        if (device.kind() == DeviceStore.Kind.FIRE_TV)
            fullButton("Browse installed apps", this::browseApps);
        else
            fullButton(relayIdLaunch(device) ? "IDs via Relay · On" : "IDs via Relay · Off",
                    this::toggleRelayIdLaunch);
        fullButton(device.kind() == DeviceStore.Kind.GOOGLE_TV ? "+ Pin ID / link" : "+ Pin app by ID", this::addShortcut);
        if (!saved.isEmpty()) fullButton("Manage pinned apps", this::manageShortcuts);
    }

    private void browseApps() {
        if (busy || device == null || device.kind() != DeviceStore.Kind.FIRE_TV) return;
        RemoteBackend target = backend;
        DeviceStore.Device selected = device;
        run("Reading installed apps…", target::listApps, apps -> {
            if (target != backend || device != selected) return;
            if (apps.isEmpty()) { setStatus("No apps returned · pin by ID."); return; }
            Set<String> pinned = new HashSet<>();
            for (AppShortcut app : shortcuts.load(selected.id())) pinned.add(app.target());
            String[] labels = new String[apps.size()];
            for (int i = 0; i < apps.size(); i++) {
                AppShortcut app = apps.get(i);
                labels[i] = (pinned.contains(app.target()) ? "★ " : "") + app.label();
            }
            setStatus(apps.size() + " apps returned");
            new AlertDialog.Builder(this).setTitle("Select app to pin")
                    .setItems(labels, (dialog, i) -> {
                        if (!busy && device == selected) pinShortcut(apps.get(i));
                    }).setNegativeButton("Cancel", null).show();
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
        new AlertDialog.Builder(this).setTitle("Launch IDs via Relay?")
                .setMessage("Requires Relay 0.1.25 or newer on this TV. In Relay, enable Remote app launches and authorize the apps you want to open. Existing package pins will use Relay; direct links are unchanged.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Enable", (dialog, which) -> {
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
            presets.add(new AppShortcut("Relay · link", "relay://open"));
            presets.add(new AppShortcut("Netflix · link", "netflix://"));
            presets.add(new AppShortcut("YouTube · link", "vnd.youtube://"));
            presets.add(new AppShortcut("Prime Video · link", "https://app.primevideo.com"));
            // Known links from the Home Assistant Android TV Remote integration / guide.
            presets.add(new AppShortcut("Plex · link", "plex://"));
            presets.add(new AppShortcut("Disney+ · link", "https://www.disneyplus.com"));
            presets.add(new AppShortcut("Twitch · link", "twitch://home"));
            presets.add(new AppShortcut("Spotify · link", "spotify://"));
            presets.add(new AppShortcut("Emby · link", "embyatv://tv.emby.embyatv/startapp"));
        }
        presets.add(new AppShortcut(google ? "Relay · ID" : "Relay", "relay.app"));
        presets.add(new AppShortcut(google ? "Kodi · ID" : "Kodi", "org.xbmc.kodi"));
        presets.add(new AppShortcut(google ? "Stremio · ID" : "Stremio", "com.stremio.one"));
        String[] labels = new String[presets.size() + 1];
        labels[0] = google ? "Enter ID or link…" : "Enter package ID…";
        for (int i = 0; i < presets.size(); i++) labels[i + 1] = presets.get(i).label();
        new AlertDialog.Builder(this).setTitle("Pin an app")
                .setItems(labels, (dialog, i) -> {
                    if (device != selected || busy) return;
                    if (i == 0) enterShortcut();
                    else pinShortcut(presets.get(i - 1));
                }).setNegativeButton("Cancel", null).show();
    }

    private void enterShortcut() {
        DeviceStore.Device selected = device;
        if (selected == null) return;
        boolean google = selected.kind() == DeviceStore.Kind.GOOGLE_TV;
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(12), 0, dp(12), 0);
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setHint("Name");
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(48)});
        form.addView(name);
        EditText target = new EditText(this);
        target.setSingleLine(true);
        target.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        target.setHint(google ? "Package ID or app link" : "Package ID");
        target.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(512)});
        form.addView(target);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Custom shortcut").setView(form)
                .setNegativeButton("Cancel", null).setPositiveButton("Pin", null).create();
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            if (busy || device != selected) { dialog.dismiss(); return; }
            String value = target.getText().toString().trim();
            if (!AppShortcut.validTarget(value, google)) { target.setError("Invalid app ID or link"); return; }
            AppShortcut app = new AppShortcut(name.getText().toString(), value);
            dialog.dismiss();
            pinShortcut(app);
        }));
        dialog.show();
    }

    private void pinShortcut(AppShortcut app) {
        if (busy || device == null || !AppShortcut.validTarget(app.target(),
                device.kind() == DeviceStore.Kind.GOOGLE_TV)) return;
        boolean saved = shortcuts.pin(device.id(), app);
        showAppsCard();
        setStatus(saved ? "Pinned · " + app.label() : "Maximum 12 pinned apps");
    }

    private void manageShortcuts() {
        if (device == null) return;
        List<AppShortcut> apps = shortcuts.load(device.id());
        String[] labels = apps.stream().map(AppShortcut::label).toArray(String[]::new);
        new AlertDialog.Builder(this).setTitle("Select app to unpin")
                .setItems(labels, (dialog, i) -> confirmUnpin(apps.get(i)))
                .setNegativeButton("Cancel", null).show();
    }
    private void confirmUnpin(AppShortcut app) {
        DeviceStore.Device selected = device;
        if (selected == null) return;
        new AlertDialog.Builder(this).setTitle("Unpin " + app.label() + "?")
                .setMessage("Remove shortcut from the watch only.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Unpin", (dialog, i) -> {
                    if (device != selected || busy) return;
                    shortcuts.unpin(selected.id(), app.target());
                    showAppsCard();
                    setStatus("Shortcut removed");
                }).show();
    }

    private void launchShortcut(AppShortcut app) {
        if (busy || !activityStarted || !interactive || backend == null) return;
        RemoteBackend target = backend;
        String launchTarget = AppShortcut.launchTarget(app.target(),
                target instanceof GoogleTvBackend && relayIdLaunch(device));
        long epoch = visibilityEpoch;
        run("Launching " + app.label() + "…", () -> {
            target.launchApp(launchTarget, () -> epoch == visibilityEpoch);
            Diagnostics.event("APP_LAUNCH", "SENT", -1);
            return true;
        }, ignored -> setStatus(target instanceof GoogleTvBackend
                ? "Sent · check TV (no launch ACK)" : "Launch request sent"));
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
        // A selected device isn't necessarily connected. Don't wake the radio for a switch.
        setStatus("Selected · tap a key");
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

    private static void protectPairingCode(EditText field) {
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setSaveEnabled(false);
        field.setImeOptions(field.getImeOptions() | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
    }

    private void askPin(String ip, String fingerprint, String name) {
        setStatus("Read PIN from your TV.");
        EditText pin = new EditText(this);
        pin.setSingleLine(true);
        // Single-use code displayed on Fire TV. Keep digits masked without requesting an account password.
        pin.setInputType(InputType.TYPE_CLASS_NUMBER);
        pin.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
        protectPairingCode(pin);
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
        protectPairingCode(code);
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
        rotary.clear();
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
                target.press(key, () -> epoch == visibilityEpoch);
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
            setStatus("TV volume unsupported");
            return;
        }
        RemoteBackend target = backend;
        long epoch = visibilityEpoch;
        rotaryInFlight = true;
        run(step > 0 ? "Volume +" : "Volume −", () -> {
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
                setStatus("TV volume unsupported");
                return;
            }
            setStatus(step > 0 ? "Volume +" : "Volume −");
            drainRotary();
        });
    }

    private void resetRotary() { rotary.clear(); rotaryInFlight = false; }

    private void setBusy(boolean value) {
        busy = value;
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
                            setStatus("Ready · try again");
                        }
                    } catch (RuntimeException error) {
                        resetRotary();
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
                    resetRotary();
                    setStatus(epoch == visibilityEpoch ? error : "Ready · try again");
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
        if (!RemoteOngoing.enabled(this)) setStatus("Ongoing activity stopped");
        else if (notificationsAllowed()) setStatus("Ongoing activity enabled");
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQUEST_NOTIFICATIONS) {
            refreshOngoing(false);
            if (!notificationsAllowed()) setStatus("Allow notifications to keep the remote on your watch face.");
            if (page == Page.SETTINGS && !busy) showSettings();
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
        cancelGooglePair("Pairing cancelled.");
        closeGoogleRemote();
        idleHandler.removeCallbacks(wifiIdleRelease);
        idleHandler.removeCallbacks(debugWifiExpiry);
        wifi.stop();
        worker.shutdown(); // in-flight discrete request may finish; no key is held.
        super.onDestroy();
    }
}
