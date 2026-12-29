package io.github.remotewatch.firetv;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import io.github.remotewatch.core.Protocol;
import io.github.remotewatch.googletv.GoogleTvIdentity;
import java.io.IOException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Collections;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONArray;
import org.json.JSONObject;

/** Authenticated, encrypted local registry. Migrate the original record only after a successful write. */
public final class DeviceStore {
    private static final String ALIAS = "remote_watch_pairing_v1";
    private static final int LIMIT = 32;
    public enum Kind { FIRE_TV, GOOGLE_TV }

    public record Device(String id, Kind kind, String name, String ip, String fingerprint, String token) {
        public Device {
            if (id == null || !id.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
                    || kind == null || !Protocol.privateIpv4(ip) || fingerprint == null
                    || !fingerprint.matches("[A-F0-9]{64}") || token == null
                    || (kind == Kind.FIRE_TV && (token.isEmpty() || token.length() > 512))
                    || (kind == Kind.GOOGLE_TV && !token.isEmpty()))
                throw new IllegalArgumentException("Invalid device record");
            name = cleanName(name, kind);
        }
        public boolean sameIdentity(Device other) {
            return other != null && kind == other.kind && fingerprint.equals(other.fingerprint);
        }
        public String typeLabel() { return kind == Kind.FIRE_TV ? "Fire TV" : "Google TV"; }
        public String label() { return name + " · " + typeLabel() + "\n" + ip; }
        public Device withName(String value) { return new Device(id, kind, value, ip, fingerprint, token); }
        public Device withIp(String value) { return new Device(id, kind, name, value, fingerprint, token); }
        public FireTvBackend.Device fireTv() {
            if (kind != Kind.FIRE_TV) throw new IllegalStateException();
            return new FireTvBackend.Device(ip, fingerprint, token);
        }
    }

    public record State(List<Device> devices, String activeId) {
        public State { devices = Collections.unmodifiableList(new ArrayList<>(devices)); }
        public Device active() {
            for (Device d : devices) if (d.id().equals(activeId)) return d;
            return null;
        }
        public Device at(Kind kind, String ip) {
            for (Device d : devices) if (d.kind() == kind && d.ip().equals(ip)) return d;
            return null;
        }
    }

    private final SharedPreferences preferences;
    public DeviceStore(Context context) {
        preferences = context.getSharedPreferences("paired_device", Context.MODE_PRIVATE);
    }
    public static String cleanName(String name, Kind kind) {
        String result = name == null ? "" : name.replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").trim();
        if (result.length() > 50) result = result.substring(0, 50);
        return result.isEmpty() ? (kind == Kind.FIRE_TV ? "Fire TV" : "Google TV") : result;
    }
    public static Device fireTv(FireTvBackend.Device d, String name) {
        return new Device(UUID.randomUUID().toString(), Kind.FIRE_TV, name, d.ip(), d.fingerprint(), d.token());
    }
    private SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(ALIAS)) {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build());
            return generator.generateKey();
        }
        return (SecretKey) store.getKey(ALIAS, null);
    }
    private JSONObject decrypt(String record, String iv) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128,
                Base64.decode(iv, Base64.NO_WRAP)));
        return new JSONObject(new String(cipher.doFinal(Base64.decode(record, Base64.NO_WRAP)),
                java.nio.charset.StandardCharsets.UTF_8));
    }
    private void write(State state) throws Exception {
        JSONArray array = new JSONArray();
        for (Device d : state.devices()) array.put(new JSONObject().put("id", d.id())
                .put("kind", d.kind().name()).put("name", d.name()).put("ip", d.ip())
                .put("fingerprint", d.fingerprint()).put("token", d.token()));
        JSONObject data = new JSONObject().put("devices", array).put("active", state.activeId() == null ? "" : state.activeId());
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] ciphertext = cipher.doFinal(data.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if (!preferences.edit().putString("registry", Base64.encodeToString(ciphertext, Base64.NO_WRAP))
                .putString("registry_iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                .remove("record").remove("iv").commit()) throw new IOException("Unable to save device registry.");
    }
    public synchronized State load() throws Exception {
        String registry = preferences.getString("registry", null);
        if (registry != null) {
            JSONObject data = decrypt(registry, preferences.getString("registry_iv", ""));
            JSONArray array = data.getJSONArray("devices");
            if (array.length() > LIMIT) throw new IOException("Invalid device registry.");
            List<Device> devices = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) {
                JSONObject d = array.getJSONObject(i);
                devices.add(new Device(d.getString("id"), Kind.valueOf(d.getString("kind")),
                        d.getString("name"), d.getString("ip"), d.getString("fingerprint"), d.getString("token")));
            }
            return new State(devices, data.optString("active", ""));
        }
        String legacy = preferences.getString("record", null);
        if (legacy == null) return new State(Collections.emptyList(), null);
        JSONObject data = decrypt(legacy, preferences.getString("iv", ""));
        Device migrated = fireTv(new FireTvBackend.Device(data.getString("ip"),
                data.getString("fingerprint"), data.getString("token")), "Fire TV");
        State state = new State(Collections.singletonList(migrated), migrated.id());
        write(state);
        return state;
    }
    public synchronized State save(Device device) throws Exception {
        State old = load();
        List<Device> next = new ArrayList<>();
        List<Device> replaced = new ArrayList<>();
        for (Device existing : old.devices()) {
            if (existing.id().equals(device.id()) ||
                    (existing.kind() == device.kind() && existing.ip().equals(device.ip()))) replaced.add(existing);
            else next.add(existing);
        }
        if (next.size() >= LIMIT) throw new IOException("Device limit reached. Forget an unused device.");
        next.add(device);
        State state = new State(next, device.id());
        write(state);
        for (Device d : replaced) if (d.kind() == Kind.GOOGLE_TV && !d.id().equals(device.id()))
            GoogleTvIdentity.delete(d.id());
        return state;
    }
    public synchronized State move(String id, int step) throws Exception {
        State old = load();
        List<Device> next = new ArrayList<>(old.devices());
        for (int i = 0; i < next.size(); i++) {
            if (!next.get(i).id().equals(id)) continue;
            int destination = i + step;
            if (destination < 0 || destination >= next.size()) return old;
            Collections.swap(next, i, destination);
            State result = new State(next, old.activeId());
            write(result);
            return result;
        }
        throw new IOException("Saved device not found.");
    }

    public synchronized State select(String id) throws Exception {
        State state = load();
        for (Device d : state.devices()) if (d.id().equals(id)) {
            if (id.equals(state.activeId())) return state;
            State selected = new State(state.devices(), id);
            write(selected);
            return selected;
        }
        throw new IOException("Saved device not found.");
    }
    public synchronized State update(Device device) throws Exception {
        State old = load();
        List<Device> next = new ArrayList<>();
        boolean updated = false;
        for (Device d : old.devices()) {
            if (d.id().equals(device.id())) { next.add(device); updated = true; }
            else {
                if (d.kind() == device.kind() && d.ip().equals(device.ip()))
                    throw new IOException("Another saved device uses this IP.");
                next.add(d);
            }
        }
        if (!updated) throw new IOException("Saved device not found.");
        State state = new State(next, old.activeId());
        write(state);
        return state;
    }
    public synchronized State forget(String id) throws Exception {
        State old = load();
        List<Device> next = new ArrayList<>();
        Device removed = null;
        for (Device d : old.devices()) {
            if (d.id().equals(id)) removed = d;
            else next.add(d);
        }
        State state = new State(next, id.equals(old.activeId()) ?
                (next.isEmpty() ? null : next.get(0).id()) : old.activeId());
        write(state);
        if (removed != null && removed.kind() == Kind.GOOGLE_TV) GoogleTvIdentity.delete(id);
        return state;
    }
}
