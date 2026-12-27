package io.github.remotewatch.core;

import java.util.Arrays;
import java.util.UUID;

/** Wire-format helpers for the foreground experimental BLE gamepad (HID over GATT). */
public final class BleHidProtocol {
    private BleHidProtocol() {}
    public static UUID uuid(int assigned) {
        return UUID.fromString(String.format(java.util.Locale.ROOT,
                "%08x-0000-1000-8000-00805f9b34fb", assigned));
    }
    public static final UUID HID_SERVICE = uuid(0x1812), BATTERY_SERVICE = uuid(0x180f),
            DEVICE_INFO_SERVICE = uuid(0x180a), HID_INFO = uuid(0x2a4a), REPORT_MAP = uuid(0x2a4b),
            CONTROL_POINT = uuid(0x2a4c), REPORT = uuid(0x2a4d), BATTERY_LEVEL = uuid(0x2a19),
            PNP_ID = uuid(0x2a50), CCC = uuid(0x2902), REPORT_REFERENCE = uuid(0x2908);
    public static byte[] hidInfo() { return new byte[]{0x11, 0x01, 0, 0}; } // HID 1.11, no wake/always-connectable
    // Bluetooth SIG test/internal identifier only, not a claim to another vendor's identity.
    public static byte[] pnpId() { return new byte[]{1, (byte)0xff, (byte)0xff, 0, 0, 0, 1}; }
    public static byte[] reportReference() { return new byte[]{0, 1}; } // no Report ID; Input Report
    public static byte[] reportMap() { return HidReports.descriptor(HidReports.Mode.GAMEPAD); }
    public static byte[] neutral() { return HidReports.neutralInput(HidReports.Mode.GAMEPAD, true, 0); }
    public static byte[] ccc(boolean enabled) { return new byte[]{(byte)(enabled ? 1 : 0), 0}; }
    public static boolean validCcc(byte[] value) {
        return value != null && value.length == 2 && value[1] == 0 && (value[0] == 0 || value[0] == 1);
    }
    public static boolean validControl(byte[] value) {
        return value != null && value.length == 1 && (value[0] == 0 || value[0] == 1);
    }
    /** ATT Read/Read Blob: the response value fits the negotiated MTU minus its opcode. */
    public static byte[] readChunk(byte[] value, int offset, int mtu) {
        if (value == null || offset < 0 || offset > value.length || mtu < 2) return null;
        return Arrays.copyOfRange(value, offset, offset + Math.min(value.length - offset, mtu - 1));
    }
}
