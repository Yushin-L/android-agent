package dev.androidagent.lab;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import javax.security.auth.x500.X500Principal;

final class DeviceKey {
    private static final String NAME = "m21-diagnostic";
    private final KeyStore store;
    DeviceKey() throws Exception {
        store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
    }
    boolean exists() throws Exception { return store.containsAlias(NAME); }
    void erase() throws Exception { store.deleteEntry(NAME); }
    void create() throws Exception {
        if (exists()) throw new IllegalStateException("Remove the previous pairing first");
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA", "AndroidKeyStore");
        gen.initialize(new KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_SIGN)
                .setKeySize(2048)
                .setCertificateSubject(new X500Principal("CN=AndroidAgent-M21"))
                // Conscrypt prepares TLS CertificateVerify before delegating the final
                // signature to AndroidKeyStore. The key remains sign-only and non-exportable.
                .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256,
                        KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PSS,
                        KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                .build());
        gen.generateKeyPair();
    }
    PrivateKey key() throws Exception { return (PrivateKey) store.getKey(NAME, null); }
    Certificate certificate() throws Exception { return store.getCertificate(NAME); }
}
