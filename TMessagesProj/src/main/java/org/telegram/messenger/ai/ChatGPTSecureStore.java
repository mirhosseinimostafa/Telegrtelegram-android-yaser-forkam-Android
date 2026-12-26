package org.telegram.messenger.ai;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Local-only storage for the ChatGPT assistant's installation identity and
 * OAuth credential records. OAuth secrets are encrypted with an Android
 * Keystore AES-GCM key and are never written to logs or exported.
 */
public final class ChatGPTSecureStore {
    private static final String PREFS = "yaser_chatgpt_assistant";
    private static final String KEY_HOST_ID = "ext_agent_host_id";
    private static final String KEY_PROFILE_PREFIX = "oauth_profile_";
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "org.telegram.messenger.chatgpt.credentials.v1";
    private static final int GCM_TAG_BITS = 128;

    private final SharedPreferences preferences;

    public ChatGPTSecureStore(Context context) {
        if (context == null) {
            throw new IllegalArgumentException("Context is required");
        }
        preferences = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Stable UUID for this installation, reused across app restarts. */
    public synchronized String getOrCreateHostId() {
        String existing = preferences.getString(KEY_HOST_ID, null);
        if (existing != null && existing.startsWith("urn:uuid:")) {
            return existing;
        }
        String created = "urn:uuid:" + UUID.randomUUID();
        preferences.edit().putString(KEY_HOST_ID, created).commit();
        return created;
    }

    /** Store one account's serialized credential record encrypted at rest. */
    public synchronized void putCredential(String profileId, String serializedRecord) throws Exception {
        validateProfileId(profileId);
        if (serializedRecord == null || serializedRecord.isEmpty()) {
            throw new IllegalArgumentException("Credential record is empty");
        }
        byte[] encrypted = encrypt(serializedRecord.getBytes(StandardCharsets.UTF_8));
        String encoded = Base64.encodeToString(encrypted, Base64.NO_WRAP);
        if (!preferences.edit().putString(KEY_PROFILE_PREFIX + profileId, encoded).commit()) {
            throw new IllegalStateException("Could not persist encrypted credentials");
        }
    }

    /** Returns the decrypted record, or null when the profile is not stored. */
    public synchronized String getCredential(String profileId) throws Exception {
        validateProfileId(profileId);
        String encoded = preferences.getString(KEY_PROFILE_PREFIX + profileId, null);
        if (encoded == null) {
            return null;
        }
        byte[] encrypted = Base64.decode(encoded, Base64.NO_WRAP);
        return new String(decrypt(encrypted), StandardCharsets.UTF_8);
    }

    public synchronized void removeCredential(String profileId) {
        validateProfileId(profileId);
        preferences.edit().remove(KEY_PROFILE_PREFIX + profileId).commit();
    }

    public synchronized void clearCredentials() {
        SharedPreferences.Editor editor = preferences.edit();
        for (String key : preferences.getAll().keySet()) {
            if (key.startsWith(KEY_PROFILE_PREFIX)) {
                editor.remove(key);
            }
        }
        editor.commit();
    }

    private static void validateProfileId(String profileId) {
        if (profileId == null || !profileId.matches("[A-Za-z0-9._-]{1,160}")) {
            throw new IllegalArgumentException("Invalid profile identifier");
        }
    }

    private byte[] encrypt(byte[] plaintext) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey());
        byte[] iv = cipher.getIV();
        byte[] ciphertext = cipher.doFinal(plaintext);
        return ByteBuffer.allocate(4 + iv.length + ciphertext.length)
                .putInt(iv.length).put(iv).put(ciphertext).array();
    }

    private byte[] decrypt(byte[] payload) throws Exception {
        ByteBuffer buffer = ByteBuffer.wrap(payload);
        if (buffer.remaining() < 4) {
            throw new IllegalArgumentException("Invalid encrypted credential record");
        }
        int ivLength = buffer.getInt();
        if (ivLength < 12 || ivLength > 16 || buffer.remaining() <= ivLength) {
            throw new IllegalArgumentException("Invalid encrypted credential record");
        }
        byte[] iv = new byte[ivLength];
        buffer.get(iv);
        byte[] ciphertext = new byte[buffer.remaining()];
        buffer.get(ciphertext);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(),
                new GCMParameterSpec(GCM_TAG_BITS, iv));
        return cipher.doFinal(ciphertext);
    }

    private SecretKey getOrCreateSecretKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance(KEYSTORE);
        keyStore.load(null);
        java.security.Key existing = keyStore.getKey(KEY_ALIAS, null);
        if (existing instanceof SecretKey) {
            return (SecretKey) existing;
        }

        KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build();
        generator.init(spec);
        return generator.generateKey();
    }
}
