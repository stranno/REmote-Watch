package io.github.remotewatch;

import android.content.Context;
import io.github.remotewatch.core.CardSwipe;
import io.github.remotewatch.googletv.GoogleTvBackend;
import relay.remote.PlaybackWire;

final class UiText {
    private UiText() {}
    static String state(Context c, PlaybackWire.State state) {
        return switch (state) {
            case PLAYING -> c.getString(R.string.ui_playing);
            case PAUSED -> c.getString(R.string.ui_paused);
            case BUFFERING -> c.getString(R.string.ui_buffering);
            case ENDED -> c.getString(R.string.ui_ended);
            case IDLE -> c.getString(R.string.ui_idle);
        };
    }

    static String destination(Context c, CardSwipe.Destination destination) {
        return switch (destination) {
            case DISABLED -> c.getString(R.string.ui_disabled);
            case REMOTE -> c.getString(R.string.ui_remote);
            case MEDIA -> c.getString(R.string.ui_media);
            case APPS -> c.getString(R.string.ui_apps);
            case DEVICES -> c.getString(R.string.ui_my_tvs);
            case SETTINGS -> c.getString(R.string.ui_settings);
            case CARDS -> c.getString(R.string.ui_cards);
            case RELAY -> "Relay";
        };
    }

    static String failure(Context c, Exception error) {
        if (error instanceof GoogleTvBackend.StartupTlsFailure) return c.getString(R.string.ui_session_closed);
        String message = String.valueOf(error.getMessage());
        if (message.startsWith("Relay: pair")) return c.getString(R.string.ui_re_pair_relay);
        if (message.startsWith("Relay: no active")) return c.getString(R.string.ui_start_relay_playback);
        if (message.contains("PIN") || message.contains("authorized")) return c.getString(R.string.ui_check_pin_or_pair_again);
        if (message.contains("code") || message.contains("rejected pairing")) return c.getString(R.string.ui_check_the_code_on_the_tv);
        if (message.contains("Wi-Fi")) return c.getString(R.string.ui_check_watch_wi_fi);
        if (message.contains("uses this IP")) return c.getString(R.string.ui_ip_already_in_use);
        if (message.startsWith("Relay:")) return c.getString(R.string.ui_relay_unreachable_refresh);
        return c.getString(R.string.ui_operation_failed_retry_or_pair_again);
    }
}
