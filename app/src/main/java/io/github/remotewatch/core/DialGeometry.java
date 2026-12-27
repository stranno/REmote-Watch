package io.github.remotewatch.core;

/** Shared drawing and hit-test geometry, independent of Android. */
public final class DialGeometry {
    private DialGeometry() {}
    public static final float HUB = .33f;
    public static final RemoteKey[] RING = {
            RemoteKey.RIGHT, RemoteKey.PLAY_PAUSE, RemoteKey.DOWN, RemoteKey.BACK,
            RemoteKey.LEFT, RemoteKey.MENU, RemoteKey.UP, RemoteKey.HOME
    };
    public static RemoteKey hit(float dx, float dy, float radius) {
        if (radius <= 0 || !Float.isFinite(dx) || !Float.isFinite(dy)) return null;
        double distance = Math.hypot(dx, dy);
        if (distance > radius) return null;
        if (distance <= radius * HUB) return RemoteKey.OK;
        double angle = Math.toDegrees(Math.atan2(dy, dx));
        int index = (int) Math.floor((angle + 360 + 22.5) % 360 / 45);
        return RING[index];
    }
}
