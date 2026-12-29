package io.github.remotewatch.bluetooth;

/** Retain an established HID session across wrist sleep without keeping the CPU awake. */
final class BleSessionPolicy {
    private BleSessionPolicy() {}

    static long backgroundMillis(boolean authorized, boolean subscribed, boolean encrypted) {
        return authorized && subscribed && encrypted ? 600_000L : 30_000L;
    }
}
