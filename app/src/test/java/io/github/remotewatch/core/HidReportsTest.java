package io.github.remotewatch.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class HidReportsTest {
    @Test public void allKeysHaveMatchingReleaseReports() {
        for (RemoteKey key : RemoteKey.values()) {
            HidReports.Report report = HidReports.forKey(key);
            assertEquals(report.id == HidReports.KEYBOARD ? 8 : 2, report.press.length);
            assertArrayEquals(new byte[report.press.length], report.release());
        }
    }

    @Test public void standardKeyboardAndConsumerUsage() {
        assertArrayEquals(new byte[]{0,0,0x52,0,0,0,0,0}, HidReports.forKey(RemoteKey.UP).press);
        assertArrayEquals(new byte[]{0,0,0x28,0,0,0,0,0}, HidReports.forKey(RemoteKey.OK).press);
        assertArrayEquals(new byte[]{0x24,0x02}, HidReports.forKey(RemoteKey.BACK).press);
        assertArrayEquals(new byte[]{(byte)0xE9,0}, HidReports.forKey(RemoteKey.VOLUME_UP).press);
        byte[] descriptor = HidReports.descriptor();
        assertTrue(descriptor.length > 50);
        assertEquals((byte)0xC0, descriptor[descriptor.length - 1]);
    }

    @Test public void keyboardVariantsHaveCorrectReportIdsAndSizes() {
        for (HidReports.Mode mode : new HidReports.Mode[]{HidReports.Mode.KEYBOARD_ONLY, HidReports.Mode.BOOT_KEYBOARD}) {
            for (boolean reportMode : new boolean[]{true, false}) {
                int id = mode == HidReports.Mode.KEYBOARD_ONLY && reportMode ? 0 : 1;
                assertTrue(mode.supportsBoot());
                assertEquals(id, mode.keyboardId(reportMode));
                for (RemoteKey key : mode.capabilities()) {
                    HidReports.Report r = HidReports.forKey(mode, reportMode, key);
                    assertEquals(id, r.id);
                    assertEquals(8, r.press.length);
                    assertArrayEquals(new byte[8], r.release());
                }
                assertArrayEquals(new byte[8], HidReports.neutralInput(mode, reportMode, id));
                assertNull(HidReports.neutralInput(mode, reportMode, 2));
                assertTrue(HidReports.keyboardOutput(mode, reportMode, id));
                assertFalse(HidReports.keyboardOutput(mode, reportMode, 2));
                assertArrayEquals(new byte[]{0,0,0x29,0,0,0,0,0},
                        HidReports.forKey(mode, reportMode, RemoteKey.BACK).press);
                assertFalse(mode.capabilities().contains(RemoteKey.VOLUME_UP));
            }
        }
        assertFalse(HidReports.Mode.STANDARD.supportsBoot());
        assertNull(HidReports.neutralInput(HidReports.Mode.STANDARD, false, 1));
    }

    @Test public void gamepadUsesHatNullStateAndButtonReports() {
        var mode = HidReports.Mode.GAMEPAD;
        assertFalse(mode.supportsBoot());
        assertArrayEquals(new byte[]{0,0,8,0,0}, HidReports.neutralInput(mode, true, 0));
        assertNull(HidReports.neutralInput(mode, false, 0));
        assertArrayEquals(new byte[]{0,0,0,0,0}, HidReports.forKey(mode, true, RemoteKey.UP).press);
        assertArrayEquals(new byte[]{0,0,2,0,0}, HidReports.forKey(mode, true, RemoteKey.RIGHT).press);
        assertArrayEquals(new byte[]{0,0,4,0,0}, HidReports.forKey(mode, true, RemoteKey.DOWN).press);
        assertArrayEquals(new byte[]{0,0,6,0,0}, HidReports.forKey(mode, true, RemoteKey.LEFT).press);
        assertArrayEquals(new byte[]{0,0,8,1,0}, HidReports.forKey(mode, true, RemoteKey.OK).press);
        assertArrayEquals(new byte[]{0,0,8,2,0}, HidReports.forKey(mode, true, RemoteKey.BACK).press);
        assertArrayEquals(new byte[]{0,0,8,0,2}, HidReports.forKey(mode, true, RemoteKey.MENU).press);
        for (RemoteKey key : mode.capabilities()) {
            var r = HidReports.forKey(mode, true, key);
            assertEquals(0, r.id);
            assertEquals(5, r.press.length);
            assertArrayEquals(new byte[]{0,0,8,0,0}, r.release());
            r.release()[2] = 0;
            assertEquals(8, r.release()[2]);
        }
    }

    @Test public void descriptorReportSizesMatchWirePayloads() {
        // Decode short HID items and count Input / Output bits per report ID.
        for (HidReports.Mode mode : HidReports.Mode.values()) {
            byte[] d = HidReports.descriptor(mode);
            java.util.Map<Integer,Integer> input = new java.util.HashMap<>();
            java.util.Map<Integer,Integer> output = new java.util.HashMap<>();
            int size = 0, count = 0, id = 0, depth = 0;
            for (int i = 0; i < d.length;) {
                int prefix = d[i++] & 255;
                int bytes = prefix & 3;
                if (bytes == 3) bytes = 4;
                assertTrue(i + bytes <= d.length);
                int value = 0;
                for (int j = 0; j < bytes; j++) value |= (d[i++] & 255) << (j * 8);
                switch (prefix & 0xFC) {
                    case 0x74 -> size = value; // report size
                    case 0x94 -> count = value; // report count
                    case 0x84 -> id = value; // report ID
                    case 0x80 -> input.merge(id, size * count, Integer::sum);
                    case 0x90 -> output.merge(id, size * count, Integer::sum);
                    case 0xA0 -> depth++;
                    case 0xC0 -> { depth--; assertTrue(depth >= 0); }
                }
            }
            assertEquals(0, depth);
            for (var entry : input.entrySet()) {
                byte[] neutral = HidReports.neutralInput(mode, true, entry.getKey());
                assertNotNull(neutral);
                assertEquals(neutral.length * 8, entry.getValue().intValue());
            }
            switch (mode) {
                case STANDARD -> {
                    assertEquals(java.util.Map.of(1,64,2,16), input);
                    assertTrue(output.isEmpty());
                    assertArrayEquals(HidReports.descriptor(), d);
                }
                case KEYBOARD_ONLY -> {
                    assertEquals(java.util.Map.of(0,64), input);
                    assertEquals(java.util.Map.of(0,8), output);
                }
                case BOOT_KEYBOARD -> {
                    assertEquals(java.util.Map.of(1,64), input);
                    assertEquals(java.util.Map.of(1,8), output);
                }
                case GAMEPAD -> {
                    assertEquals(java.util.Map.of(0,40), input);
                    assertTrue(output.isEmpty());
                }
                case MEDIA_REMOTE -> {
                    assertEquals(java.util.Map.of(0,16), input);
                    assertTrue(output.isEmpty());
                }
            }
        }
    }

    @Test public void modeSelectionDefaultsToStandardAndUnsupportedKeysFail() {
        assertEquals(HidReports.Mode.STANDARD, HidReports.Mode.fromPreference(null));
        assertEquals(HidReports.Mode.STANDARD, HidReports.Mode.fromPreference("obsolete"));
        for (HidReports.Mode mode : HidReports.Mode.values())
            assertEquals(mode, HidReports.Mode.fromPreference(mode.name()));
        for (HidReports.Mode mode : HidReports.Mode.values()) {
            for (RemoteKey key : RemoteKey.values()) {
                if (mode.capabilities().contains(key)) continue;
                try {
                    HidReports.forKey(mode, true, key);
                    fail("Unsupported key must not generate a different action");
                } catch (IllegalArgumentException expected) {}
            }
        }
    }
}
