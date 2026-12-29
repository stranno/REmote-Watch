package io.github.remotewatch.firetv;

import io.github.remotewatch.core.Protocol;
import io.github.remotewatch.core.AppShortcut;
import io.github.remotewatch.core.RemoteBackend;
import io.github.remotewatch.core.RemoteKey;
import io.github.remotewatch.core.CommandGuard;
import java.io.IOException;
import java.util.EnumSet;
import java.util.Set;
import org.json.JSONObject;
import org.json.JSONArray;
import org.json.JSONTokener;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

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

    public FireTvBackend(WifiSession session, Device device) {
        transport = new WifiTransport(session);
        this.device = device;
    }
    public static String inspect(WifiSession session, String ip) throws Exception {
        return new WifiTransport(session).inspect(ip);
    }
    public static void requestPin(WifiSession session, String ip, String fingerprint) throws Exception {
        new WifiTransport(session).request(ip, fingerprint, "POST", "/v1/FireTV/pin/display",
                null, new JSONObject().put("friendlyName", "REmote Watch").toString());
    }
    public static Device verifyPin(WifiSession session, String ip, String fingerprint, String pin) throws Exception {
        if (!pin.matches("[0-9]{4}")) throw new IOException("Enter the four-digit PIN.");
        WifiTransport wire = new WifiTransport(session);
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
            new FireTvBackend(session, candidate).ping();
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

    /** Community-documented Lightning endpoints (hms-homelab/hms-firetv, MIT).
     * Catalog is explicitly requested and bounded; icon URLs are ignored.
     */
    @Override public List<AppShortcut> listApps() throws Exception {
        String reply = transport.request(device.ip(), device.fingerprint(), "GET", "/v1/FireTV/appsV2",
                device.token(), null, 512 * 1024);
        return parseApps(reply);
    }

    static List<AppShortcut> parseApps(String reply) throws Exception {
        Object root = new JSONTokener(reply).nextValue();
        JSONArray array = root instanceof JSONArray list ? list : null;
        if (root instanceof JSONObject object) {
            for (String wrapper : new String[]{"apps", "appsV2", "result"}) {
                array = object.optJSONArray(wrapper);
                if (array != null) break;
            }
        }
        if (array == null) throw new IOException("Unexpected TV app catalogue.");
        List<AppShortcut> output = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < array.length() && output.size() < 256; i++) {
            JSONObject item = array.optJSONObject(i);
            if (item == null || item.optBoolean("isShortcutApp", false)
                    || !item.optBoolean("isInstalled", true)) continue;
            String id = item.optString("appId", "");
            if (!AppShortcut.packageId(id) || !seen.add(id)) continue;
            output.add(new AppShortcut(item.opt("name") instanceof String name ? name : id, id));
        }
        output.sort(Comparator.comparing(AppShortcut::label, String.CASE_INSENSITIVE_ORDER));
        return output;
    }

    @Override public void launchApp(String target, CommandGuard guard) throws Exception {
        if (!AppShortcut.packageId(target)) throw new IOException("Use a Fire TV package ID.");
        transport.command(guard, device.ip(), device.fingerprint(), "/v1/FireTV/app/" + target, device.token());
    }

    @Override public void press(RemoteKey key, CommandGuard guard) throws Exception {
        transport.command(guard, device.ip(), device.fingerprint(), Protocol.fireTvPath(key), device.token());
    }
}
