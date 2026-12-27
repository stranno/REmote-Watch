package io.github.remotewatch.core;

/** Local card gestures. Left-to-right deliberately has no binding: it belongs to Wear OS. */
public final class CardSwipe {
    public enum Direction { LEFT, UP, DOWN }

    public enum Destination {
        DISABLED("Disabled"), REMOTE("Remote"), MEDIA("Media"), APPS("Apps"),
        DEVICES("My TVs"), SETTINGS("Settings"), CARDS("Cards"), RELAY("Relay");
        public final String label;
        Destination(String label) { this.label = label; }
    }

    public enum Binding {
        LEFT("←", Destination.MEDIA), UP("↑", Destination.SETTINGS),
        DOWN("↓", Destination.DEVICES), CARD_LEFT("←", Destination.REMOTE);
        public final String symbol;
        public final Destination defaultTarget;
        Binding(String symbol, Destination defaultTarget) {
            this.symbol = symbol;
            this.defaultTarget = defaultTarget;
        }
        public String preferenceKey() { return "gesture." + name(); }
        /** Preserve the old horizontal destination when the direction was corrected. */
        public String previousPreferenceKey() {
            return switch (this) {
                case LEFT -> "gesture.RIGHT";
                case CARD_LEFT -> "gesture.CARD_RIGHT";
                default -> preferenceKey();
            };
        }
        public Destination target(String saved) {
            if (saved != null) {
                try { return Destination.valueOf(saved); }
                catch (IllegalArgumentException ignored) {}
            }
            return defaultTarget;
        }
        public Destination effectiveTarget(boolean enabled, String saved) {
            return enabled ? target(saved) : Destination.DISABLED;
        }
    }

    private CardSwipe() {}

    public static Binding binding(boolean remote, Direction direction) {
        if (direction == null) return null;
        if (!remote) return direction == Direction.LEFT ? Binding.CARD_LEFT : null;
        return switch (direction) {
            case LEFT -> Binding.LEFT;
            case UP -> Binding.UP;
            case DOWN -> Binding.DOWN;
        };
    }

    public static boolean interior(float x, float y, float width, float height, float edge, boolean round) {
        if (x < edge || y < edge || x > width - edge || y > height - edge) return false;
        return !round || Math.hypot(x - width / 2f, y - height / 2f)
                <= Math.min(width, height) / 2f - edge;
    }

    /** A deliberate gesture may be rejected by the host rather than captured. */
    public static boolean deliberate(float dx, float dy, float threshold) {
        float x = Math.abs(dx), y = Math.abs(dy);
        return (x >= threshold && x > y * 1.4f) || (y >= threshold && y > x * 1.4f);
    }

    public static Direction direction(float dx, float dy, float threshold) {
        if (!deliberate(dx, dy, threshold)) return null;
        if (Math.abs(dx) > Math.abs(dy)) return dx < 0 ? Direction.LEFT : null;
        return dy > 0 ? Direction.DOWN : Direction.UP;
    }
}
