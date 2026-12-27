package io.github.remotewatch;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import androidx.core.app.NotificationCompat;
import androidx.wear.ongoing.OngoingActivity;
import androidx.wear.ongoing.Status;
import android.os.SystemClock;
import relay.remote.PlaybackWire;

/** A passive Wear OS entry point. No service, timer, radio lease or wake lock. */
final class RemoteOngoing {
    private static final String CHANNEL = "remote_session";
    private static final int ID = 121;
    private static final String PREFS = "remote_ongoing";

    private RemoteOngoing() {}

    static boolean enabled(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("enabled", true);
    }

    static void setEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("enabled", enabled).apply();
        if (!enabled) cancel(context);
    }

    static void cancel(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) manager.cancel(ID);
    }

    static void publish(Context context, String name) { publish(context, name, null); }

    static void publishPlayback(Context context, String name, PlaybackWire.Snapshot snapshot) {
        publish(context, name, snapshot);
    }

    private static void publish(Context context, String name, PlaybackWire.Snapshot snapshot) {
        if (!enabled(context)) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null || !manager.areNotificationsEnabled()) return;
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Remote session",
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Return to your selected remote from the watch face.");
        channel.setShowBadge(false);
        channel.enableVibration(false);
        channel.setSound(null, null);
        manager.createNotificationChannel(channel);
        if (manager.getNotificationChannel(CHANNEL).getImportance() == NotificationManager.IMPORTANCE_NONE) return;
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        Intent launch = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent touch = PendingIntent.getActivity(context, 0, launch, flags);
        Intent stopAction = new Intent(context, OngoingStopReceiver.class);
        PendingIntent stop = PendingIntent.getBroadcast(context, 0, stopAction, flags);
        NotificationCompat.Builder notification = new NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_remote_status)
                .setContentTitle("REmote Watch")
                .setContentText(name)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setContentIntent(touch)
                .setDeleteIntent(stop)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setLocalOnly(true)
                .setShowWhen(false)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .addAction(0, "End session", stop);
        OngoingActivity.Builder ongoingBuilder = new OngoingActivity.Builder(context, ID, notification)
                .setStaticIcon(R.drawable.ic_remote_status)
                .setTouchIntent(touch);
        if (snapshot != null) {
            long remaining = snapshot.remaining(0);
            if (remaining >= 0 && snapshot.state == PlaybackWire.State.PLAYING) {
                String finish = android.text.format.DateFormat.getTimeFormat(context)
                        .format(new java.util.Date(System.currentTimeMillis() + remaining));
                notification.setContentText(name + " · ≈ end " + finish);
                // Wear OS renders an estimate from the last snapshot without any app timer/radio wake.
                ongoingBuilder.setStatus(new Status.Builder().addTemplate("≈ #left# left")
                        .addPart("left", new Status.TimerPart(SystemClock.elapsedRealtime() + remaining)).build());
            } else {
                String state = "Relay · " + snapshot.state.name();
                notification.setContentText(state);
                ongoingBuilder.setStatus(new Status.Builder().addTemplate("#state#")
                        .addPart("state", new Status.TextPart(state)).build());
            }
        }
        OngoingActivity ongoing = ongoingBuilder.build();
        ongoing.apply(context);
        try {
            manager.notify(ID, notification.build());
        } catch (SecurityException ignored) {
            // Notification permission can be revoked while the application is open.
        }
    }
}
