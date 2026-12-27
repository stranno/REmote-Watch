package io.github.remotewatch.core;

/** In-app gestures only. Leave the outer screen/round rim to Wear OS. */
public final class CardSwipe {
    public enum Direction { LEFT, RIGHT, UP, DOWN }
    private CardSwipe() {}
    public static boolean interior(float x, float y, float width, float height, float edge, boolean round) {
        if (x < edge || y < edge || x > width - edge || y > height - edge) return false;
        return !round || Math.hypot(x - width / 2f, y - height / 2f)
                <= Math.min(width, height) / 2f - edge;
    }
    public static Direction direction(float dx, float dy, float threshold, boolean vertical) {
        float x = Math.abs(dx), y = Math.abs(dy);
        if (x >= threshold && x > y * 1.4f) return dx > 0 ? Direction.RIGHT : Direction.LEFT;
        if (vertical && y >= threshold && y > x * 1.4f) return dy > 0 ? Direction.DOWN : Direction.UP;
        return null;
    }
}
