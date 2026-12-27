package io.github.remotewatch.core;

import java.net.URI;
import java.util.Locale;

/** Explicitly pinned app IDs or Google TV app links; never use as a watch-side URL. */
public record AppShortcut(String label, String target) {
    public AppShortcut {
        label = label == null ? "" : label.replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").trim();
        if (label.length() > 48) label = label.substring(0, 48);
        target = target == null ? "" : target.trim();
        if (!validTarget(target, true)) throw new IllegalArgumentException("Invalid package ID or app link.");
        if (label.isEmpty()) label = target.substring(0, Math.min(48, target.length()));
    }
    public static boolean packageId(String value) {
        return value != null && value.length() <= 200 && value.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+");
    }
    public static boolean validTarget(String value, boolean links) {
        if (packageId(value)) return true;
        if (!links || value == null || value.length() > 512 || value.matches(".*[\\p{Cntrl}\\s].*")) return false;
        try {
            URI uri = URI.create(value);
            String scheme = uri.getScheme();
            if (scheme == null || uri.getRawSchemeSpecificPart().isEmpty()) return false;
            return switch (scheme.toLowerCase(Locale.ROOT)) {
                case "file", "content", "javascript", "data", "intent" -> false;
                default -> true;
            };
        } catch (IllegalArgumentException e) { return false; }
    }
    public static String googleLink(String target) {
        if (!validTarget(target, true)) throw new IllegalArgumentException("Invalid app link.");
        return packageId(target) ? "market://launch?id=" + target : target;
    }
}
