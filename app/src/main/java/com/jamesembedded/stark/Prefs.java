package com.jamesembedded.stark;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import com.jamesembedded.stark.core.LlmClient;
import com.jamesembedded.stark.core.UrlPolicy;

import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Settings. API keys are encrypted with a key that stays in the Android Keystore, and are stored per server. */
final class Prefs {
    private static final String ALIAS = "stark_api_keys";
    final SharedPreferences sp;

    Prefs(Context c) { sp = c.getSharedPreferences("stark", Context.MODE_PRIVATE); }

    boolean local() { return sp.getBoolean("local", false); }
    void setLocal(boolean on) { sp.edit().putBoolean("local", on).apply(); }
    String get(String key) { return sp.getString(key, ""); }
    String accent() { return sp.getString("accent", "en-IN"); }

    boolean ready() {
        String p = local() ? "local_" : "cloud_";
        return !get(p + "url").isEmpty() && !get(p + "model").isEmpty();
    }

    LlmClient client() {
        if (local()) return new LlmClient(get("local_url"), "", get("local_model"));
        String url = get("cloud_url");
        return new LlmClient(url, apiKey(url), get("cloud_model"));
    }

    String apiKey(String url) {
        String stored = sp.getString("key_" + UrlPolicy.hostOf(url), "");
        if (stored.isEmpty()) return "";
        try {
            byte[] b = Base64.decode(stored, Base64.NO_WRAP);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, secret(), new GCMParameterSpec(128, b, 0, 12));
            return new String(c.doFinal(b, 12, b.length - 12), "UTF-8");
        } catch (Exception e) {
            return ""; // the Keystore entry is gone, so the user has to enter the key again
        }
    }

    void saveApiKey(String url, String key) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, secret());
        byte[] iv = c.getIV();
        byte[] enc = c.doFinal(key.getBytes("UTF-8"));
        byte[] all = new byte[iv.length + enc.length];
        System.arraycopy(iv, 0, all, 0, iv.length);
        System.arraycopy(enc, 0, all, iv.length, enc.length);
        sp.edit().putString("key_" + UrlPolicy.hostOf(url), Base64.encodeToString(all, Base64.NO_WRAP)).apply();
    }

    private static SecretKey secret() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        SecretKey k = (SecretKey) ks.getKey(ALIAS, null);
        if (k != null) return k;
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return g.generateKey();
    }
}
