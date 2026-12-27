package io.github.remotewatch.firetv;

import android.content.Context;
import io.github.remotewatch.core.Protocol;
import io.github.remotewatch.core.RemoteBackend;
import io.github.remotewatch.core.RemoteKey;
import java.io.IOException;
import java.util.EnumSet;
import java.util.Set;
import org.json.JSONObject;

/**
 * LAN remote protocol, independently implemented from Firehose Remote's
 * published protocol notes (docs/protocol.md; MIT).
 */
public final class FireTvBackend implements RemoteBackend {
    public static final class Device {
        private final String ip;
        private final String fingerprint;
        private final String token;
        public Device(String ip, String fingerprint, String token) {
            this.ip = ip;
            this.fingerprint = fingerprint;
            this.token = token;
        }
        public String ip() { return ip; }
        public String fingerprint() { return fingerprint; }
        public String token() { return token; }
    }
    private final WifiTransport transport;
    private final Device device;

    public FireTvBackend(Context context, Device device) {
        transport = new WifiTransport(context);
        this.device = device;
    }
    public static String inspect(Context context, String ip) throws Exception {
        return new WifiTransport(context).inspect(ip);
    }
    public static void requestPin(Context context, String ip, String fingerprint) throws Exception {
        new WifiTransport(context).request(ip, fingerprint, "POST", "/v1/FireTV/pin/display",
                null, new JSONObject().put("friendlyName", "REmote Watch").toString());
    }
    public static Device verifyPin(Context context, String ip, String fingerprint, String pin) throws Exception {
        if (!pin.matches("[0-9]{4}")) throw new IOException("Enter the four-digit PIN.");
        WifiTransport wire = new WifiTransport(context);
        for (int attempt = 0; attempt < 4; attempt++) {
            String reply = wire.request(ip, fingerprint, "POST", "/v1/FireTV/pin/verify", null,
                    new JSONObject().put("pin", pin).toString());
            String token = new JSONObject(reply).optString("description", "");
            if ("OK".equals(token)) {
                if (attempt < 3) Thread.sleep(1000);
                continue;
            }
            if (!token.matches("[A-Za-z0-9._~+/=-]{4,512}"))
                throw new IOException("PIN verification did not return a valid token.");
            Device candidate = new Device(ip, fingerprint, token);
            // Validate that this really is an authorized token before persisting.
            new FireTvBackend(context, candidate).ping();
            return candidate;
        }
        throw new IOException("PIN accepted but no token returned. Request a new PIN.");
    }

    @Override public String name() { return "Fire TV · " + device.ip(); }
    @Override public void ping() throws Exception { get("/v1/FireTV/status"); }

    private String get(String path) throws Exception {
        return transport.request(device.ip(), device.fingerprint(), "GET", path, device.token(), null);
    }

    public static EnumSet<RemoteKey> basicKeys() {
        return EnumSet.of(RemoteKey.UP, RemoteKey.DOWN, RemoteKey.LEFT, RemoteKey.RIGHT,
                RemoteKey.OK, RemoteKey.BACK, RemoteKey.HOME, RemoteKey.MENU, RemoteKey.PLAY_PAUSE);
    }

    @Override public Set<RemoteKey> capabilities() throws Exception {
        EnumSet<RemoteKey> keys = basicKeys();
        JSONObject info = new JSONObject(get("/v1/FireTV"));
        if (info.optBoolean("isVolumeControlsSupported", false)) {
            keys.add(RemoteKey.VOLUME_UP);
            keys.add(RemoteKey.VOLUME_DOWN);
            keys.add(RemoteKey.MUTE);
        }
        return keys;
    }

    @Override public void press(RemoteKey key) throws Exception {
        transport.request(device.ip(), device.fingerprint(), "POST", Protocol.fireTvPath(key), device.token(), null);
    }
}
