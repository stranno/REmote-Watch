package io.github.remotewatch.googletv;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import io.github.remotewatch.core.Diagnostics;
import java.math.BigInteger;
import java.security.interfaces.RSAPublicKey;
import javax.crypto.Cipher;
import java.io.IOException;
import java.net.Socket;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.security.Principal;
import java.util.Date;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.security.auth.x500.X500Principal;

/** Individual non-exportable RSA client identity for each paired Google TV. */
public final class GoogleTvIdentity {
    private final PrivateKey key;
    final X509Certificate certificate;
    private static String alias(String id) {
        if (id == null || !id.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
            throw new IllegalArgumentException("Invalid TV identity");
        return "remote_watch_tv_" + id;
    }
    private static KeyStore store() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        return ks;
    }
    private GoogleTvIdentity(PrivateKey key, X509Certificate cert) {
        this.key = key; certificate = cert;
    }
    static GoogleTvIdentity create(String id) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore");
        generator.initialize(new KeyGenParameterSpec.Builder(alias(id),
                KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                .setKeySize(2048).setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256,
                        KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                // Conscrypt's RSA TLS callback pads/hashes in software and asks
                // AndroidKeyStore for the raw private-key operation. The
                // Keystore Cipher maps private-key ENCRYPT_MODE to PURPOSE_SIGN.
                // Authorize PaddingMode.NONE without granting ENCRYPT/DECRYPT.
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                .setCertificateSubject(new X500Principal("CN=REmote Watch"))
                .setCertificateNotBefore(new Date(System.currentTimeMillis() - 86400000L))
                .setCertificateNotAfter(new Date(System.currentTimeMillis() + 315360000000L))
                .build());
        generator.generateKeyPair();
        GoogleTvIdentity identity = load(id);
        identity.checkRawSigning();
        return identity;
    }

    /** Exercise the exact hardware operation required by Conscrypt before
     * attempting pairing. No network, private key export, or input logging. */
    private void checkRawSigning() throws Exception {
        long started = Diagnostics.now();
        try {
            RSAPublicKey publicKey = (RSAPublicKey) certificate.getPublicKey();
            byte[] sample = new byte[(publicKey.getModulus().bitLength() + 7) / 8];
            // A local synthetic encoded message, definitely below the modulus.
            sample[sample.length - 1] = 42;
            Cipher cipher = Cipher.getInstance("RSA/ECB/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key);
            byte[] result = cipher.doFinal(sample);
            if (!new BigInteger(1, result).modPow(publicKey.getPublicExponent(), publicKey.getModulus())
                    .equals(new BigInteger(1, sample)))
                throw new IOException("Client RSA signature verification failed.");
            Diagnostics.event("GTV_KEY", "RAW_SIGN_OK", Diagnostics.now() - started);
        } catch (Exception error) {
            Diagnostics.event("GTV_KEY", "RAW_SIGN_FAILED " + error.getClass().getSimpleName(),
                    Diagnostics.now() - started);
            throw new IOException("Google TV RSA signing unavailable on this watch.", error);
        }
    }

    static GoogleTvIdentity load(String id) throws Exception {
        KeyStore ks = store();
        PrivateKey key = (PrivateKey) ks.getKey(alias(id), null);
        X509Certificate cert = (X509Certificate) ks.getCertificate(alias(id));
        if (key == null || cert == null) throw new IOException("Google TV identity missing. Pair again.");
        return new GoogleTvIdentity(key, cert);
    }
    public static void delete(String id) {
        try { store().deleteEntry(alias(id)); }
        catch (Exception ignored) { /* Orphan is inaccessible except to this app; never delete another identity. */ }
    }
    X509ExtendedKeyManager keyManager() {
        return new X509ExtendedKeyManager() {
            @Override public String[] getClientAliases(String type, Principal[] issuers) {
                return type != null && type.startsWith("RSA") ? new String[]{"tv"} : null;
            }
            @Override public String chooseClientAlias(String[] types, Principal[] issuers, Socket socket) {
                if (types != null) for (String type : types) if (getClientAliases(type, issuers) != null) return "tv";
                return null;
            }
            @Override public String chooseEngineClientAlias(String[] types, Principal[] issuers, javax.net.ssl.SSLEngine engine) {
                return chooseClientAlias(types, issuers, null);
            }
            @Override public String[] getServerAliases(String type, Principal[] issuers) { return null; }
            @Override public String chooseServerAlias(String type, Principal[] issuers, Socket socket) { return null; }
            @Override public X509Certificate[] getCertificateChain(String alias) {
                return "tv".equals(alias) ? new X509Certificate[]{certificate} : null;
            }
            @Override public PrivateKey getPrivateKey(String alias) { return "tv".equals(alias) ? key : null; }
        };
    }
}
