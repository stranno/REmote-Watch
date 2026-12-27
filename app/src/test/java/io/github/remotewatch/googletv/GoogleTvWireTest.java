package io.github.remotewatch.googletv;

import io.github.remotewatch.core.RemoteKey;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class GoogleTvWireTest {
    private static byte[] hex(String value) {
        byte[] bytes = new byte[value.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        return bytes;
    }
    @Test public void pairingPackets() throws Exception {
        assertArrayEquals(hex("080210c80152190a0961747672656d6f7465120c52456d6f7465205761746368"),
                GoogleTvWire.pairRequest());
    }
    @Test public void configurationAndKeyPackets() throws Exception {
        assertArrayEquals(hex("080210c801a201080a04080310061801"), GoogleTvWire.pairOptions());
        assertArrayEquals(hex("080210c801f201080a04080310061001"), GoogleTvWire.pairConfiguration());
        assertArrayEquals(hex("520408171003"), GoogleTvWire.press(RemoteKey.OK));
        assertArrayEquals(hex("520508a4011003"), GoogleTvWire.press(RemoteKey.MUTE));
        assertArrayEquals(hex("4a020807"), GoogleTvWire.pong(7));
        assertArrayEquals(hex("12020863"), GoogleTvWire.active(99));
        List<GoogleTvWire.Field> cfg = GoogleTvWire.parse(GoogleTvWire.nested(
                GoogleTvWire.parse(GoogleTvWire.configure(99)), 1));
        assertEquals(99, GoogleTvWire.number(cfg, 1));
    }
    @Test public void appLinksUseNegotiatedFeatureAndField90() throws Exception {
        assertTrue((GoogleTvWire.FEATURES & GoogleTvWire.APP_LINK) != 0);
        List<GoogleTvWire.Field> fields = GoogleTvWire.parse(GoogleTvWire.launchApp("relay.app"));
        List<GoogleTvWire.Field> nested = GoogleTvWire.parse(GoogleTvWire.nested(fields, 90));
        assertEquals("https://play.google.com/apps/launch?id=relay.app", new String(GoogleTvWire.nested(nested, 1),
                java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("com.android.vending", new String(GoogleTvWire.nested(nested, 2),
                java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(1, GoogleTvWire.number(nested, 3));
    }
    @Test public void publisherLinksRemainDirect() throws Exception {
        List<GoogleTvWire.Field> netflix = GoogleTvWire.parse(GoogleTvWire.nested(
                GoogleTvWire.parse(GoogleTvWire.launchApp("netflix://")), 90));
        assertEquals("netflix://", new String(GoogleTvWire.nested(netflix, 1),
                java.nio.charset.StandardCharsets.UTF_8));
        assertNull(GoogleTvWire.field(netflix, 2));
        assertNull(GoogleTvWire.field(netflix, 3));
        List<GoogleTvWire.Field> prime = GoogleTvWire.parse(GoogleTvWire.nested(
                GoogleTvWire.parse(GoogleTvWire.launchApp("https://app.primevideo.com")), 90));
        assertEquals("com.amazon.amazonvideo.livingroom", new String(GoogleTvWire.nested(prime, 2),
                java.nio.charset.StandardCharsets.UTF_8));
        assertNull(GoogleTvWire.field(prime, 3));
    }
    @Test public void relayLinksDoNotUsePlayResolverOrFallback() throws Exception {
        for (String link : new String[]{"relay://open", "relay://launch?id=org.xbmc.kodi"}) {
            List<GoogleTvWire.Field> nested = GoogleTvWire.parse(GoogleTvWire.nested(
                    GoogleTvWire.parse(GoogleTvWire.launchApp(link)), 90));
            assertEquals(link, new String(GoogleTvWire.nested(nested, 1),
                    java.nio.charset.StandardCharsets.UTF_8));
            assertNull(GoogleTvWire.field(nested, 2));
            assertNull(GoogleTvWire.field(nested, 3));
        }
    }
    @Test public void framingSupportsMultipleAndLargeMessages() throws Exception {
        byte[] first = GoogleTvWire.press(RemoteKey.UP), second = new byte[300];
        Arrays.fill(second, (byte) 42);
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        GoogleTvWire.sendFrame(wire, first);
        GoogleTvWire.sendFrame(wire, second);
        ByteArrayInputStream in = new ByteArrayInputStream(wire.toByteArray());
        assertArrayEquals(first, GoogleTvWire.readFrame(in));
        assertArrayEquals(second, GoogleTvWire.readFrame(in));
        assertEquals(0, in.available());
    }
    @Test public void rejectsBadFramesAndStatus() throws Exception {
        for (String invalid : new String[]{"00", "8000", "8004", "80808080808080808002", "818004"}) {
            try { GoogleTvWire.readFrame(new ByteArrayInputStream(hex(invalid))); fail(invalid); }
            catch (IOException expected) {}
        }
        try { GoogleTvWire.expectPair(hex("0802109203ca0200"), 41); fail(); }
        catch (IOException expected) {}
        GoogleTvWire.expectPair(hex("080210c801ca0200"), 41);
    }
    @Test public void pairingHashUsesUnsignedRsaAndValidatesDisplayedCode() throws Exception {
        RSAPublicKey client = rsa("80ff", "010001");
        RSAPublicKey server = rsa("dead", "0102");
        assertArrayEquals(hex("21944026d3b050507f8c3617b8175227a6a95f73f13fdc063ab64bdadb4b0c8e"),
                GoogleTvWire.pairingSecret(client, server, "210304"));
        try { GoogleTvWire.pairingSecret(client, server, "000304"); fail(); }
        catch (IOException expected) {}
    }
    private static RSAPublicKey rsa(String modulus, String exponent) {
        return new RSAPublicKey() {
            @Override public BigInteger getModulus() { return new BigInteger(modulus, 16); }
            @Override public BigInteger getPublicExponent() { return new BigInteger(exponent, 16); }
            @Override public String getAlgorithm() { return "RSA"; }
            @Override public String getFormat() { return "X.509"; }
            @Override public byte[] getEncoded() { return new byte[0]; }
        };
    }
}
