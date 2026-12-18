package com.xedstudio.mediadl;

import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class Vault {
    private static final String NAME = "media-dl.device";

    private static SecretKey key() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(NAME)) {
            SecretKey existing = (SecretKey) store.getKey(NAME, null);
            if (existing != null) return existing;
        }
        KeyGenerator gen = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(
                NAME,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes("GCM")
            .setEncryptionPaddings("NoPadding")
            .build());
        return gen.generateKey();
    }

    static boolean isPaired(SharedPreferences prefs) {
        return prefs.contains("sealed") && prefs.contains("nonce");
    }

    static String deviceId(SharedPreferences prefs) {
        return prefs.getString("device", "");
    }

    static void clear(SharedPreferences prefs) {
        prefs.edit()
            .remove("token")
            .remove("device")
            .remove("nonce")
            .remove("sealed")
            .apply();
    }

    static void save(SharedPreferences prefs, String value, String id) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] data = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
        if (!prefs.edit()
                .remove("token")
                .putString("device", id)
                .putString("nonce", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                .putString("sealed", Base64.encodeToString(data, Base64.NO_WRAP))
                .commit()) {
            throw new IOException("Cannot save device key");
        }
    }

    static String read(SharedPreferences prefs) throws IOException {
        if (!isPaired(prefs)) {
            throw new IOException("Device is not paired");
        }
        try {
            byte[] iv = Base64.decode(prefs.getString("nonce", ""), Base64.DEFAULT);
            byte[] sealed = Base64.decode(prefs.getString("sealed", ""), Base64.DEFAULT);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(sealed), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IOException("Device key invalidated. Please pair again.", e);
        }
    }
}
