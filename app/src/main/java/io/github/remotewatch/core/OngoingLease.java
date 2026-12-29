package io.github.remotewatch.core;

/** Pure monotonic deadline arithmetic: no callbacks, timers or Android dependencies. */
public final class OngoingLease {
    public static final int DEFAULT_MINUTES = 15;
    private static final long MINUTE = 60_000L;
    private static final long GRACE = 5 * MINUTE;
    private static final long MAX_PLAYBACK = 24 * 60 * MINUTE;
    private static final int[] MINUTES = {1, 5, 10, 15, 30, 60};

    private long lastUse = -1;
    private long endAt = -1;
    private long playbackDeadline = -1;

    public static int[] minutes() { return MINUTES.clone(); }

    public static int validMinutes(int minutes) {
        for (int option : MINUTES) if (minutes == option) return minutes;
        return DEFAULT_MINUTES;
    }

    public void touch(long now) {
        lastUse = now;
        // A new interaction after predicted playback expiry is a new remote session.
        if (playbackDeadline >= 0 && now >= playbackDeadline) clearPlayback();
    }

    public void observe(long now, boolean playing, long remaining) {
        if (!playing || remaining < 0) {
            clearPlayback();
            return;
        }
        endAt = now + remaining;
        playbackDeadline = now + Math.min(MAX_PLAYBACK, Math.min(remaining, MAX_PLAYBACK) + GRACE);
    }

    public void clearPlayback() {
        endAt = -1;
        playbackDeadline = -1;
    }

    public long playbackRemaining(long now) {
        return playbackDeadline < 0 || now >= playbackDeadline ? -1 : Math.max(0, endAt - now);
    }

    public long timeout(long now, int minutes) {
        if (playbackDeadline >= 0) return Math.max(0, playbackDeadline - now);
        return lastUse < 0 ? 0 : Math.max(0, lastUse + validMinutes(minutes) * MINUTE - now);
    }
}
