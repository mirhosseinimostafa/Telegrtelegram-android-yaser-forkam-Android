package org.telegram.messenger.proxy;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.telegram.messenger.ai.ChatGPTSecureStore;
import org.telegram.utils.proxy.ProxySettings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Persistent encrypted store for automatically discovered proxy candidates.
 * It is separate from Telegram's manual proxy list.
 */
public final class ProxyPoolRepository {
    public static final int DEFAULT_CAPACITY = 50;
    public static final int DEFAULT_FAILURE_LIMIT = 2;
    private static final String SECURE_PROFILE = "automatic_proxy_pool_v1";

    public static final class Entry {
        public final ProxySettings settings;
        public final String source;
        public final long addedAt;
        public final long checkedAt;
        public final long pingMs;
        public final int consecutiveFailures;
        public final boolean available;

        private Entry(ProxySettings settings, String source, long addedAt,
                      long checkedAt, long pingMs, int failures, boolean available) {
            this.settings = settings;
            this.source = source;
            this.addedAt = addedAt;
            this.checkedAt = checkedAt;
            this.pingMs = pingMs;
            this.consecutiveFailures = failures;
            this.available = available;
        }
    }

    private final ChatGPTSecureStore secureStore;
    private final int capacity;
    private final int failureLimit;

    public ProxyPoolRepository(Context context) {
        this(context, DEFAULT_CAPACITY, DEFAULT_FAILURE_LIMIT);
    }

    public ProxyPoolRepository(Context context, int capacity, int failureLimit) {
        if (context == null) throw new IllegalArgumentException("Context is required");
        if (capacity < 1 || capacity > 500) throw new IllegalArgumentException("Invalid pool capacity");
        if (failureLimit < 1 || failureLimit > 5) throw new IllegalArgumentException("Invalid failure limit");
        secureStore = new ChatGPTSecureStore(context.getApplicationContext());
        this.capacity = capacity;
        this.failureLimit = failureLimit;
    }

    /** Adds a valid, not-yet-tested candidate; duplicate settings are ignored. */
    public synchronized boolean addCandidate(ProxySettings settings, String source) {
        if (settings == null || !settings.isValid()) return false;
        List<Entry> entries = readEntries();
        for (Entry entry : entries) {
            if (entry.settings.equals(settings)) return false;
        }
        entries.add(new Entry(settings, safeSource(source), System.currentTimeMillis(),
                0L, Long.MAX_VALUE, 0, false));
        trimToCapacity(entries);
        writeEntries(entries);
        return contains(entries, settings);
    }

    /** First failure quarantines; the configured consecutive-failure limit removes. */
    public synchronized boolean recordCheck(ProxySettings settings, long pingMs) {
        if (settings == null) return false;
        List<Entry> entries = readEntries();
        for (int i = 0; i < entries.size(); i++) {
            Entry old = entries.get(i);
            if (!old.settings.equals(settings)) continue;
            boolean success = pingMs >= 0;
            int failures = success ? 0 : old.consecutiveFailures + 1;
            if (!success && failures >= failureLimit) {
                entries.remove(i);
                writeEntries(entries);
                return false;
            }
            entries.set(i, new Entry(old.settings, old.source, old.addedAt,
                    System.currentTimeMillis(), success ? pingMs : Long.MAX_VALUE,
                    failures, success));
            writeEntries(entries);
            return true;
        }
        return false;
    }

    /** Available entries first, ordered by measured latency. */
    public synchronized List<Entry> getEntries() {
        List<Entry> entries = readEntries();
        Collections.sort(entries, Comparator
                .comparing((Entry e) -> !e.available)
                .thenComparingLong(e -> e.pingMs)
                .thenComparingLong(e -> e.addedAt));
        return Collections.unmodifiableList(entries);
    }

    public synchronized List<Entry> getAvailableEntries() {
        List<Entry> result = new ArrayList<>();
        for (Entry entry : getEntries()) if (entry.available) result.add(entry);
        return Collections.unmodifiableList(result);
    }

    public synchronized Entry findEntry(ProxySettings settings) {
        if (settings == null) return null;
        for (Entry entry : readEntries()) {
            if (entry.settings.equals(settings)) return entry;
        }
        return null;
    }

    public synchronized void clearAutomaticPool() {
        secureStore.removeCredential(SECURE_PROFILE);
    }

    public int getCapacity() {
        return capacity;
    }

    private void trimToCapacity(List<Entry> entries) {
        if (entries.size() <= capacity) return;
        Collections.sort(entries, Comparator
                .comparing((Entry e) -> !e.available)
                .thenComparingLong(e -> e.pingMs)
                .thenComparingLong(e -> e.addedAt));
        while (entries.size() > capacity) entries.remove(entries.size() - 1);
    }

    private static boolean contains(List<Entry> entries, ProxySettings settings) {
        for (Entry entry : entries) if (entry.settings.equals(settings)) return true;
        return false;
    }

    private List<Entry> readEntries() {
        List<Entry> result = new ArrayList<>();
        try {
            String raw = secureStore.getCredential(SECURE_PROFILE);
            JSONArray array = new JSONArray(raw == null ? "[]" : raw);
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) continue;
                ProxySettings settings = ProxySettings.builder()
                        .setType(ProxySettings.intToType(item.optInt("type", 0)))
                        .setAddress(item.optString("address", ""))
                        .setPort(item.optInt("port", 0))
                        .setUser(item.optString("user", ""))
                        .setPassword(item.optString("password", ""))
                        .setSecret(item.optString("secret", ""))
                        .build();
                if (!settings.isValid()) continue;
                long storedPing = item.optLong("ping_ms", -1L);
                long ping = storedPing < 0 ? Long.MAX_VALUE : storedPing;
                result.add(new Entry(settings, safeSource(item.optString("source", "")),
                        item.optLong("added_at", 0L), item.optLong("checked_at", 0L),
                        ping, Math.max(0, item.optInt("failures", 0)),
                        item.optBoolean("available", false)));
            }
        } catch (Exception ignored) {
            // Never fall back to plaintext if encrypted storage cannot be read.
        }
        return result;
    }

    private void writeEntries(List<Entry> entries) {
        JSONArray array = new JSONArray();
        for (Entry entry : entries) {
            JSONObject item = new JSONObject();
            try {
                item.put("type", ProxySettings.typeToInt(entry.settings.getType()));
                item.put("address", entry.settings.getAddress());
                item.put("port", entry.settings.getPort());
                item.put("user", entry.settings.getUser());
                item.put("password", entry.settings.getPassword());
                item.put("secret", entry.settings.getSecret());
                item.put("source", entry.source);
                item.put("added_at", entry.addedAt);
                item.put("checked_at", entry.checkedAt);
                item.put("ping_ms", entry.pingMs == Long.MAX_VALUE ? -1L : entry.pingMs);
                item.put("failures", entry.consecutiveFailures);
                item.put("available", entry.available);
                array.put(item);
            } catch (JSONException ignored) {
                // Skip a malformed record without corrupting the remaining pool.
            }
        }
        try {
            secureStore.putCredential(SECURE_PROFILE, array.toString());
        } catch (Exception ignored) {
            // Deliberately do not persist proxy credentials in plaintext.
        }
    }

    private static String safeSource(String source) {
        if (source == null) return "";
        String value = source.trim();
        return value.length() > 300 ? value.substring(0, 300) : value;
    }
}
