package io.github.remotewatch.core;

/** Protocol mappings and local-address validation, independent of Android. */
public final class Protocol {
    private Protocol() {}
    public static boolean privateIpv4(String host) {
        if (host == null || !host.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) return false;
        String[] parts = host.split("\\.");
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            // Reject ambiguous octal notation and malformed addresses.
            if (parts[i].length() > 1 && parts[i].startsWith("0")) return false;
            octets[i] = Integer.parseInt(parts[i]);
            if (octets[i] > 255) return false;
        }
        return octets[0] == 10
                || (octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31)
                || (octets[0] == 192 && octets[1] == 168);
    }

    /** Bodyless discrete presses avoid stranded keyDown events after a disconnect. */
    public static String fireTvPath(RemoteKey key) {
        String action = switch (key) {
            case UP -> "dpad_up";
            case DOWN -> "dpad_down";
            case LEFT -> "dpad_left";
            case RIGHT -> "dpad_right";
            case OK -> "select";
            case BACK -> "back";
            case HOME -> "home";
            case MENU -> "menu";
            case VOLUME_UP -> "volume_up";
            case VOLUME_DOWN -> "volume_down";
            case MUTE -> "mute";
            case PLAY_PAUSE -> null;
        };
        return action == null ? "/v1/media?action=play" : "/v1/FireTV?action=" + action;
    }
}
