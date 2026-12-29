package io.github.remotewatch.googletv;

import java.util.Locale;

final class StartupAlert {
    private StartupAlert() {}
    static String classify(Throwable failure) {
        String value = String.valueOf(failure.getMessage()).toLowerCase(Locale.ROOT).replace('_', ' ');
        for (String alert : new String[]{"unknown ca", "bad certificate", "certificate unknown",
                "certificate expired", "certificate revoked", "certificate required", "handshake failure"})
            if (value.contains(alert)) return alert.replace(' ', '_').toUpperCase(Locale.ROOT);
        return "UNCLASSIFIED";
    }
}
