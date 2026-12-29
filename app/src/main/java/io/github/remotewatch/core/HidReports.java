package io.github.remotewatch.core;

import java.util.EnumSet;
import java.util.Set;

/** Classic HID descriptor and report variants. Standard remains unchanged. */
public final class HidReports {
    private HidReports() {}
    public static final int KEYBOARD = 1, CONSUMER = 2;
    public enum Mode {
        STANDARD("Standard"),
        KEYBOARD_ONLY("Keyboard only"),
        BOOT_KEYBOARD("Boot keyboard"),
        GAMEPAD("Gamepad"),
        MEDIA_REMOTE("Media remote");
        public final String label;
        Mode(String label) { this.label = label; }

        public boolean keyboard() { return this == KEYBOARD_ONLY || this == BOOT_KEYBOARD; }
        public boolean supportsBoot() { return keyboard(); }
        public int keyboardId(boolean reportMode) {
            return this == KEYBOARD_ONLY && reportMode ? 0 : KEYBOARD;
        }
        public Set<RemoteKey> capabilities() {
            if (this == STANDARD || this == MEDIA_REMOTE) return EnumSet.allOf(RemoteKey.class);
            return EnumSet.of(RemoteKey.UP, RemoteKey.DOWN, RemoteKey.LEFT, RemoteKey.RIGHT,
                    RemoteKey.OK, RemoteKey.BACK, RemoteKey.MENU);
        }
        public static Mode fromPreference(String name) {
            try { return valueOf(name); }
            catch (IllegalArgumentException | NullPointerException ignored) { return STANDARD; }
        }
    }

    /** A plain six-key-rollover keyboard, including the conventional LED output. */
    private static byte[] keyboardDescriptor(boolean reportId) {
        int[] fields = {
            0x05,0x01,0x09,0x06,0xA1,0x01,
            0x05,0x07,0x19,0xE0,0x29,0xE7,0x15,0x00,0x25,0x01,0x75,0x01,0x95,0x08,0x81,0x02,
            0x75,0x08,0x95,0x01,0x81,0x01,
            0x05,0x08,0x19,0x01,0x29,0x05,0x95,0x05,0x75,0x01,0x91,0x02,
            0x95,0x01,0x75,0x03,0x91,0x01,
            0x05,0x07,0x19,0x00,0x29,0x65,0x15,0x00,0x25,0x65,0x75,0x08,0x95,0x06,0x81,0x00,0xC0
        };
        byte[] result = new byte[fields.length + (reportId ? 2 : 0)];
        for (int i = 0, j = 0; i < fields.length; i++) {
            result[j++] = (byte) fields[i];
            if (reportId && i == 5) { result[j++] = (byte) 0x85; result[j++] = KEYBOARD; }
        }
        return result;
    }

    /** Two centered signed axes, nullable 8-way hat, sixteen buttons; five bytes. */
    private static byte[] gamepadDescriptor() {
        int[] fields = {
            0x05,0x01,0x09,0x05,0xA1,0x01,
            0x09,0x30,0x09,0x31,0x15,0x81,0x25,0x7F,0x75,0x08,0x95,0x02,0x81,0x02,
            0x09,0x39,0x15,0x00,0x25,0x07,0x35,0x00,0x46,0x3B,0x01,0x65,0x14,
            0x75,0x04,0x95,0x01,0x81,0x42,
            0x65,0x00,0x35,0x00,0x45,0x00,0x75,0x04,0x95,0x01,0x81,0x01,
            0x05,0x09,0x19,0x01,0x29,0x10,0x15,0x00,0x25,0x01,0x75,0x01,0x95,0x10,0x81,0x02,0xC0
        };
        byte[] data = new byte[fields.length];
        for (int i = 0; i < fields.length; i++) data[i] = (byte) fields[i];
        return data;
    }

    public static byte[] descriptor(Mode mode) {
        return switch (mode) {
            case STANDARD -> descriptor();
            case KEYBOARD_ONLY -> keyboardDescriptor(false);
            case BOOT_KEYBOARD -> keyboardDescriptor(true);
            case GAMEPAD -> gamepadDescriptor();
            case MEDIA_REMOTE -> mediaDescriptor();
        };
    }

    /** Neutral input, excluding report ID (Android prepends it). Null for an invalid ID/mode. */
    public static byte[] neutralInput(Mode mode, boolean reportMode, int id) {
        if (!reportMode && !mode.supportsBoot()) return null;
        return switch (mode) {
            case STANDARD -> id == KEYBOARD ? new byte[8] : id == CONSUMER ? new byte[2] : null;
            case KEYBOARD_ONLY, BOOT_KEYBOARD -> id == mode.keyboardId(reportMode) ? new byte[8] : null;
            case GAMEPAD -> id == 0 ? new byte[]{0,0,8,0,0} : null;
            case MEDIA_REMOTE -> id == 0 ? new byte[2] : null;
        };
    }

    public static boolean keyboardOutput(Mode mode, boolean reportMode, int id) {
        return mode.keyboard() && id == mode.keyboardId(reportMode);
    }

    public static Report forKey(Mode mode, boolean reportMode, RemoteKey key) {
        if (!mode.capabilities().contains(key) || (!reportMode && !mode.supportsBoot()))
            throw new IllegalArgumentException("Unsupported HID key or protocol");
        if (mode == Mode.STANDARD) return forKey(key);
        if (mode == Mode.MEDIA_REMOTE) {
            // Consumer page Menu controls; the host decides which usages it maps.
            int usage = switch (key) {
                case UP -> 0x42; case DOWN -> 0x43; case LEFT -> 0x44; case RIGHT -> 0x45;
                case OK -> 0x41; case MENU -> 0x40; case BACK -> 0x224; case HOME -> 0x223;
                case PLAY_PAUSE -> 0xCD; case VOLUME_UP -> 0xE9; case VOLUME_DOWN -> 0xEA; case MUTE -> 0xE2;
            };
            return new Report(0, new byte[]{(byte) usage, (byte)(usage >>> 8)});
        }
        if (mode.keyboard()) {
            int usage = switch (key) {
                case UP -> 0x52; case DOWN -> 0x51; case LEFT -> 0x50; case RIGHT -> 0x4F;
                case OK -> 0x28; case BACK -> 0x29; case MENU -> 0x65;
                default -> throw new IllegalArgumentException("Unsupported keyboard key");
            };
            return new Report(mode.keyboardId(reportMode), new byte[]{0,0,(byte) usage,0,0,0,0,0});
        }
        byte[] press = neutralInput(Mode.GAMEPAD, true, 0);
        switch (key) {
            case UP -> press[2] = 0;
            case RIGHT -> press[2] = 2;
            case DOWN -> press[2] = 4;
            case LEFT -> press[2] = 6;
            case OK -> press[3] = 1;      // button 1
            case BACK -> press[3] = 2;    // button 2
            case MENU -> press[4] = 2;    // button 10 (Start on common mappings)
            default -> throw new IllegalArgumentException("Unsupported gamepad key");
        }
        return new Report(0, press, neutralInput(Mode.GAMEPAD, true, 0));
    }
    /** Consumer-only Application Collection, one 16-bit usage, no report ID. */
    private static byte[] mediaDescriptor() {
        return new byte[]{0x05,0x0C,0x09,0x01,(byte)0xA1,0x01,
                0x15,0x00,0x26,(byte)0xFF,0x03,0x19,0x00,0x2A,(byte)0xFF,0x03,
                0x75,0x10,(byte)0x95,0x01,(byte)0x81,0x00,(byte)0xC0};
    }

    public static byte[] descriptor() {
        int[] values = {
            0x05,0x01,0x09,0x06,0xA1,0x01,0x85,0x01,
            0x05,0x07,0x19,0xE0,0x29,0xE7,0x15,0x00,0x25,0x01,0x75,0x01,0x95,0x08,0x81,0x02,
            0x95,0x01,0x75,0x08,0x81,0x01,
            0x95,0x06,0x75,0x08,0x15,0x00,0x25,0x65,0x05,0x07,0x19,0x00,0x29,0x65,0x81,0x00,0xC0,
            0x05,0x0C,0x09,0x01,0xA1,0x01,0x85,0x02,
            0x15,0x00,0x26,0xFF,0x03,0x19,0x00,0x2A,0xFF,0x03,0x75,0x10,0x95,0x01,0x81,0x00,0xC0
        };
        byte[] data = new byte[values.length];
        for (int i = 0; i < values.length; i++) data[i] = (byte) values[i];
        return data;
    }
    public static final class Report {
        public final int id;
        public final byte[] press;
        private final byte[] neutral;
        private Report(int id, byte[] press) { this(id, press, new byte[press.length]); }
        private Report(int id, byte[] press, byte[] neutral) {
            this.id = id; this.press = press; this.neutral = neutral;
        }
        public byte[] release() { return neutral.clone(); }
    }
    private static Report keyboard(int usage) {
        return new Report(KEYBOARD, new byte[]{0,0,(byte) usage,0,0,0,0,0});
    }
    private static Report consumer(int usage) {
        return new Report(CONSUMER, new byte[]{(byte) usage,(byte) (usage >>> 8)});
    }
    public static Report forKey(RemoteKey key) {
        return switch (key) {
            case UP -> keyboard(0x52);
            case DOWN -> keyboard(0x51);
            case LEFT -> keyboard(0x50);
            case RIGHT -> keyboard(0x4F);
            case OK -> keyboard(0x28);
            case MENU -> keyboard(0x65);
            case BACK -> consumer(0x224);
            case HOME -> consumer(0x223);
            case PLAY_PAUSE -> consumer(0xCD);
            case VOLUME_UP -> consumer(0xE9);
            case VOLUME_DOWN -> consumer(0xEA);
            case MUTE -> consumer(0xE2);
        };
    }
}
