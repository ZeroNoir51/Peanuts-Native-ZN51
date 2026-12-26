package dev.peanuts.cloud;
// zn51: new file. The SSH login key of cloud saves, in the Android Keystore.

import android.content.Context;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.IOException;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;

/**
 * An ECDSA P-256 key made once in the Android Keystore (the phone's secure hardware where it has one). The app asks it to sign the SSH login and never
 * holds its private half: no file, no backup, nothing adb or another app can read. Uninstalling the app (or Settings › Cloud saves › New key) loses it,
 * and the server then needs the new public key.
 */
public final class CloudKey {
    private CloudKey() {}

    static final String ALIAS = "zn51-cloud-ssh";

    public static synchronized EcIdentity identity(Context c) throws IOException {
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (!ks.containsAlias(ALIAS)) make();
            PrivateKey priv = (PrivateKey) ks.getKey(ALIAS, null);
            ECPublicKey pub = (ECPublicKey) ks.getCertificate(ALIAS).getPublicKey();
            return new EcIdentity(priv, pub, "peanuts-zn51@" + (Build.MODEL == null ? "android" : Build.MODEL.replaceAll("[^A-Za-z0-9._-]", "")));
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("the Android Keystore could not give the cloud save key: " + e, e);
        }
    }

    /** A new key in place of the old one: the server needs the new public key */
    public static synchronized void renew() throws IOException {
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS);
            make();
        } catch (Exception e) {
            throw new IOException("the Android Keystore could not make a new key: " + e, e);
        }
    }

    private static void make() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
        g.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build());
        g.generateKeyPair();
    }
}
