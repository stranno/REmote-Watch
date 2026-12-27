package io.github.remotewatch.core;

import android.os.Debug;
import android.os.SystemClock;
import android.util.Log;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Locale;

/** Bounded, opt-out, in-memory diagnostics. Never pass device data or exception messages. */
public final class Diagnostics {
    public static final String TAG = "REmoteWatch";
    private static final int EVENT_LIMIT = 240;
    private static final int SAMPLE_LIMIT = 80;
    private static final ArrayDeque<String> events = new ArrayDeque<>();
    private static final Stats wifi = new Stats(), hid = new Stats(), google = new Stats();
    private static boolean enabled = true;

    private Diagnostics() {}
    public static synchronized boolean enabled() { return enabled; }
    public static synchronized void enable(boolean value) {
        enabled = value;
        if (!value) {
            events.clear();
            wifi.clear();
            hid.clear();
            google.clear();
        }
    }
    public static long now() { return SystemClock.elapsedRealtime(); }
    public static synchronized void event(String stage, String result, long elapsed) {
        if (!enabled) return;
        String line = String.format(Locale.ROOT, "%s %s%s", stage, result,
                elapsed >= 0 ? " " + elapsed + " ms" : "");
        if (events.size() == EVENT_LIMIT) events.removeFirst();
        String stamped = "+" + now() + " " + line;
        events.addLast(stamped);
        Log.i(TAG, stamped);
    }
    public static void failure(String stage, Exception error, long start) {
        event(stage, error.getClass().getSimpleName(), now() - start);
    }
    public static synchronized void command(boolean bluetooth, boolean googleTv, RemoteKey key, boolean ok, long elapsed) {
        if (!enabled) return;
        Stats s = bluetooth ? hid : googleTv ? google : wifi;
        if (ok) {
            if (s.times.size() == SAMPLE_LIMIT) s.times.removeFirst();
            s.times.addLast(elapsed);
        } else s.failures++;
        event((bluetooth ? "HID" : googleTv ? "GTV" : "WIFI") + " " + key.name(), ok ? "OK" : "FAIL", elapsed);
    }
    private static final class Stats {
        final ArrayDeque<Long> times = new ArrayDeque<>();
        long failures;
        void clear() { times.clear(); failures = 0; }
        String summary() {
            if (times.isEmpty()) return "No successful commands; failures " + failures;
            long[] sorted = new long[times.size()];
            long total = 0;
            int i = 0;
            for (long t : times) { sorted[i++] = t; total += t; }
            Arrays.sort(sorted);
            return String.format(Locale.ROOT, "n=%d · last %d ms\nMean %.1f · p95 %d ms\nFailures %d",
                    sorted.length, times.getLast(), (double) total / sorted.length,
                    sorted[(int) Math.ceil(sorted.length * .95) - 1], failures);
        }
    }
    public static synchronized String snapshot() {
        if (!enabled) return "DBG disabled. Enable to collect new events.";
        Debug.MemoryInfo mem = new Debug.MemoryInfo();
        Debug.getMemoryInfo(mem);
        StringBuilder out = new StringBuilder(String.format(Locale.ROOT,
                "PSS %.1f MiB\nJava heap %.1f MiB used\n\nFire TV (HTTP completed)\n%s\n\nGoogle TV (socket write)\n%s\n\nBluetooth (local report accepted)\n%s\n\nRecent events (watch uptime ms)\n",
                mem.getTotalPss() / 1024.0,
                (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1048576.0,
                wifi.summary(), google.summary(), hid.summary()));
        for (String line : events) out.append(line).append('\n');
        return out.toString();
    }
}
