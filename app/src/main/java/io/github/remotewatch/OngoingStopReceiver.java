package io.github.remotewatch;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Only invoked through our immutable notification action. */
public final class OngoingStopReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        RemoteOngoing.setEnabled(context, false);
    }
}
