package io.github.remotewatch.core;

/** Fractional detents with a small, cancellable signed backlog. UI-thread owned. */
public final class RotarySteps {
    public static final int MAX_PENDING = 4;
    private double fraction;
    private int pending;
    public void add(float delta) {
        if (!Float.isFinite(delta)) return;
        fraction += Math.max(-MAX_PENDING, Math.min(MAX_PENDING, delta));
        int steps = (int) fraction;
        fraction -= steps;
        pending = Math.max(-MAX_PENDING, Math.min(MAX_PENDING, pending + steps));
    }
    public int take() {
        int step = Integer.signum(pending);
        pending -= step;
        return step;
    }
    public void clear() { pending = 0; fraction = 0; }
}
