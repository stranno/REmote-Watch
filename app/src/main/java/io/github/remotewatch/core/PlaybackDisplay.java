package io.github.remotewatch.core;

import java.util.Locale;

public final class PlaybackDisplay {
    private PlaybackDisplay() {}

    public static String time(long millis) {
        if (millis < 0) return "—";
        long seconds = millis / 1000;
        if (seconds < 3600) return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
        return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    }

    /** Per mille, or -1 for media with no known timeline. */
    public static int progress(long position, long duration) {
        if (duration <= 0 || position < 0) return -1;
        return (int)Math.min(1000d, 1000d * position / duration);
    }
}
