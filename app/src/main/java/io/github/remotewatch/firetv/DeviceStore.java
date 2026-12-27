package io.github.remotewatch.firetv;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import io.github.remotewatch.core.Protocol;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONObject;

/** Encrypt pairing metadata and token as a single authenticated record. No backup. */
public final class DeviceStore {
    private static final String ALIAS = "remote_watch_pairing_v1";
    private final SharedPreferences preferences;

    public DeviceStore(Context context) {
        preferences = context.getSharedPreferences("paired_device", Context.MODE_PRIVATE);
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

    public void save(FireTvBackend.Device device) throws Exception {
        JSONObject data = new JSONObject().put("ip", device.ip()).put("fingerprint", device.fingerprint())
                .put("token", device.token());
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] ciphertext = cipher.doFinal(data.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if (!preferences.edit().putString("record", Base64.encodeToString(ciphertext, Base64.NO_WRAP))
                .putString("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP)).commit()) {
            throw new java.io.IOException("Unable to save pairing.");
        }
    }

    public FireTvBackend.Device load() throws Exception {
        String record = preferences.getString("record", null);
        if (record == null) return null;
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128,
                Base64.decode(preferences.getString("iv", ""), Base64.NO_WRAP)));
        JSONObject data = new JSONObject(new String(cipher.doFinal(Base64.decode(record, Base64.NO_WRAP)),
                java.nio.charset.StandardCharsets.UTF_8));
        String ip = data.getString("ip"), fp = data.getString("fingerprint"), token = data.getString("token");
        if (!Protocol.privateIpv4(ip) || !fp.matches("[A-F0-9]{64}") || token.isEmpty())
            throw new java.io.IOException("Invalid pairing record.");
        return new FireTvBackend.Device(ip, fp, token);
    }

    public void clear() { preferences.edit().clear().apply(); }
}
