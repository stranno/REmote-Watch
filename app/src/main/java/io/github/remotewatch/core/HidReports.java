package io.github.remotewatch.core;

/** Standard keyboard + consumer control HID reports, no vendor-specific protocol. */
public final class HidReports {
    private HidReports() {}
    public static final int KEYBOARD = 1, CONSUMER = 2;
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
        private Report(int id, byte[] press) { this.id = id; this.press = press; }
        public byte[] release() { return new byte[press.length]; }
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
