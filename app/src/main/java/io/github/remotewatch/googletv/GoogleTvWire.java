package io.github.remotewatch.googletv;

import io.github.remotewatch.core.RemoteKey;
import io.github.remotewatch.core.AppShortcut;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Minimal independent protobuf wire implementation of the Google TV Remote v2
 * and Polo pairing messages. Protocol reference: tronikos/androidtvremote2
 * (polo.proto, remotemessage.proto, pairing.py, remote.py; Apache-2.0).
 * Only the fields used for pairing, session setup, ping and key injection are emitted.
 */
final class GoogleTvWire {
    static final int MAX_FRAME = 65536;
    static final int FEATURES = 1 | 2 | 32 | 64 | 512; // ping, key, power, volume, app link
    static final int KEY = 2, VOLUME = 64, APP_LINK = 512;
    private GoogleTvWire() {}
    static final class Builder {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        Builder number(int field, long value) {
            varint(out, field * 8L); varint(out, value); return this;
        }
        Builder bytes(int field, byte[] value) {
            varint(out, field * 8L + 2); varint(out, value.length);
            out.write(value, 0, value.length); return this;
        }
        Builder text(int field, String value) { return bytes(field, value.getBytes(StandardCharsets.UTF_8)); }
        Builder nested(int field, Builder value) { return bytes(field, value.build()); }
        byte[] build() { return out.toByteArray(); }
    }
    private static void varint(ByteArrayOutputStream out, long value) {
        while ((value & ~127L) != 0) { out.write((int) (value & 127) | 128); value >>>= 7; }
        out.write((int) value);
    }
    private static long readVarint(InputStream in) throws IOException {
        long answer = 0;
        for (int shift = 0; shift <= 63; shift += 7) {
            int b = in.read();
            if (b < 0) throw new EOFException("Google TV connection closed.");
            if (shift == 63 && (b & 254) != 0) throw new IOException("Invalid protobuf varint.");
            answer |= (long)(b & 127) << shift;
            if ((b & 128) == 0) return answer;
        }
        throw new IOException("Invalid protobuf varint.");
    }
    private static byte[] readBytes(InputStream in, long size) throws IOException {
        if (size < 0 || size > MAX_FRAME) throw new IOException("Invalid Google TV message length.");
        byte[] buffer = new byte[(int) size];
        int offset = 0;
        while (offset < buffer.length) {
            int n = in.read(buffer, offset, buffer.length - offset);
            if (n <= 0) throw new EOFException("Incomplete Google TV message.");
            offset += n;
        }
        return buffer;
    }
    static byte[] readFrame(InputStream in) throws IOException {
        long size = readVarint(in);
        if (size == 0) throw new IOException("Empty Google TV message.");
        return readBytes(in, size);
    }
    static void sendFrame(OutputStream out, byte[] payload) throws IOException {
        if (payload.length == 0 || payload.length > MAX_FRAME) throw new IOException("Invalid message size.");
        ByteArrayOutputStream len = new ByteArrayOutputStream();
        varint(len, payload.length); len.writeTo(out); out.write(payload); out.flush();
    }
    static final class Field {
        final int id;
        final long number;
        final byte[] bytes;
        Field(int id, long value, byte[] bytes) { this.id = id; this.number = value; this.bytes = bytes; }
    }
    static List<Field> parse(byte[] value) throws IOException {
        ByteArrayInputStream in = new ByteArrayInputStream(value);
        List<Field> fields = new ArrayList<>();
        while (in.available() != 0) {
            long tag = readVarint(in);
            if (tag <= 0 || tag >>> 3 > 536870911 || fields.size() >= 1024) throw new IOException("Invalid protobuf tag.");
            int id = (int) (tag >>> 3);
            if (id == 0) throw new IOException("Invalid protobuf field.");
            switch ((int) (tag & 7)) {
                case 0 -> fields.add(new Field(id, readVarint(in), null));
                case 2 -> fields.add(new Field(id, 0, readBytes(in, readVarint(in))));
                case 1 -> readBytes(in, 8);
                case 5 -> readBytes(in, 4);
                default -> throw new IOException("Unsupported protobuf wire type.");
            }
        }
        return fields;
    }
    static Field field(List<Field> fields, int id) {
        for (Field f : fields) if (f.id == id) return f;
        return null;
    }
    static long number(List<Field> fields, int id) {
        Field f = field(fields, id); return f != null && f.bytes == null ? f.number : 0;
    }
    static byte[] nested(List<Field> fields, int id) throws IOException {
        Field f = field(fields, id);
        if (f == null || f.bytes == null) throw new IOException("Unexpected Google TV message.");
        return f.bytes;
    }
    private static Builder pairing() { return new Builder().number(1, 2).number(2, 200); }
    static byte[] pairRequest() {
        return pairing().nested(10, new Builder().text(1, "atvremote").text(2, "REmote Watch")).build();
    }
    private static Builder encoding() { return new Builder().number(1, 3).number(2, 6); }
    static byte[] pairOptions() {
        return pairing().nested(20, new Builder().nested(1, encoding()).number(3, 1)).build();
    }
    static byte[] pairConfiguration() {
        return pairing().nested(30, new Builder().nested(1, encoding()).number(2, 1)).build();
    }
    static byte[] pairSecret(byte[] secret) {
        return pairing().nested(40, new Builder().bytes(1, secret)).build();
    }
    static void expectPair(byte[] payload, int id) throws IOException {
        List<Field> fields = parse(payload);
        if (number(fields, 2) != 200) throw new IOException("Google TV rejected pairing. Request a new code.");
        nested(fields, id);
    }
    private static byte[] unsigned(BigInteger n) {
        byte[] bytes = n.toByteArray();
        return bytes.length > 1 && bytes[0] == 0 ? Arrays.copyOfRange(bytes, 1, bytes.length) : bytes;
    }
    static byte[] pairingSecret(RSAPublicKey client, RSAPublicKey server, String code) throws Exception {
        if (code == null || !code.matches("[0-9A-Fa-f]{6}")) throw new IOException("Enter six hexadecimal characters.");
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        for (RSAPublicKey key : new RSAPublicKey[]{client, server}) {
            sha.update(unsigned(key.getModulus())); sha.update(unsigned(key.getPublicExponent()));
        }
        sha.update(new byte[]{(byte) Integer.parseInt(code.substring(2, 4), 16),
                (byte) Integer.parseInt(code.substring(4, 6), 16)});
        byte[] result = sha.digest();
        if ((result[0] & 255) != Integer.parseInt(code.substring(0, 2), 16))
            throw new IOException("Code does not match this TV. Check the code or pair again.");
        return result;
    }
    static byte[] configure(int features) {
        return new Builder().nested(1, new Builder().number(1, features).nested(2,
                new Builder().number(3, 1).text(4, "1").text(5, "atvremote").text(6, "1.0.0"))).build();
    }
    static byte[] active(int features) {
        return new Builder().nested(2, new Builder().number(1, features)).build();
    }
    static byte[] pong(long id) {
        return new Builder().nested(9, new Builder().number(1, id)).build();
    }
    static byte[] launchApp(String target) {
        // Remote Service also accepts resolver package (field 2) and store-page fallback
        // (field 3). The old market://launch route stopped resolving on newer Google Play.
        // Protocol reference: sonalder-darlene/libremote-android-tv PROTOCOL.md.
        Builder request = new Builder().text(1, AppShortcut.googleLink(target));
        if (AppShortcut.packageId(target)) {
            request.text(2, "com.android.vending").number(3, 1);
        } else if ("https://app.primevideo.com".equals(target)) {
            // Restrict known HTTPS links to their app instead of the TV browser.
            request.text(2, "com.amazon.amazonvideo.livingroom");
        } else if ("https://www.disneyplus.com".equals(target)) {
            request.text(2, "com.disney.disneyplus");
        }
        // relay:// links intentionally have NO resolver package or store fallback.
        // Some Remote Service versions cannot see sideloaded packages by ID.
        return new Builder().nested(90, request).build();
    }
    static byte[] press(RemoteKey key) {
        int code = switch (key) {
            case HOME -> 3; case BACK -> 4;
            case UP -> 19; case DOWN -> 20; case LEFT -> 21; case RIGHT -> 22; case OK -> 23;
            case VOLUME_UP -> 24; case VOLUME_DOWN -> 25; case MENU -> 82;
            case PLAY_PAUSE -> 85; case MUTE -> 164;
        };
        return new Builder().nested(10, new Builder().number(1, code).number(2, 3)).build();
    }
}
