package org.telegram.messenger.ai;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Default-deny permission state for assistant tools. The assistant must check
 * these grants immediately before reading Telegram data or invoking a tool.
 * UI confirmation for sensitive/destructive actions is still required.
 */
public final class ChatGPTAssistantPermissions {
    public enum Capability {
        SELECTED_CHATS,
        LOCAL_FILES,
        PROXY_MANAGER,
        PROXY_HUNTER,
        APP_SETTINGS
    }

    private static final String PREFS = "yaser_chatgpt_assistant_permissions";
    private static final String PREFIX = "grant_";
    private static final String SELECTED_DIALOGS = "selected_dialog_ids";
    private static final String PROXY_HUNTER_DIALOGS = "proxy_hunter_dialog_ids";
    private final SharedPreferences preferences;

    public ChatGPTAssistantPermissions(Context context) {
        if (context == null) {
            throw new IllegalArgumentException("Context is required");
        }
        preferences = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public boolean isGranted(Capability capability) {
        return capability != null
                && preferences.getBoolean(PREFIX + capability.name(), false);
    }

    /** Grant or revoke one capability after an explicit user action in the UI. */
    public void setGranted(Capability capability, boolean granted) {
        if (capability == null) {
            throw new IllegalArgumentException("Capability is required");
        }
        SharedPreferences.Editor editor = preferences.edit()
                .putBoolean(PREFIX + capability.name(), granted);
        if (capability == Capability.SELECTED_CHATS && !granted) {
            editor.remove(SELECTED_DIALOGS);
        }
        if (capability == Capability.PROXY_HUNTER && !granted) {
            editor.remove(PROXY_HUNTER_DIALOGS);
        }
        editor.apply();
    }

    /**
     * Replaces the allowlist of dialog IDs selected by the user. An empty list
     * means no Telegram conversation is accessible to the assistant.
     */
    public void setSelectedDialogIds(Set<Long> dialogIds) {
        if (dialogIds == null || dialogIds.isEmpty()) {
            preferences.edit().remove(SELECTED_DIALOGS).apply();
            return;
        }
        Set<String> encoded = new HashSet<>();
        for (Long id : dialogIds) {
            if (id != null && id != 0L) {
                encoded.add(Long.toString(id));
            }
        }
        if (encoded.isEmpty()) {
            preferences.edit().remove(SELECTED_DIALOGS).apply();
        } else {
            preferences.edit().putStringSet(SELECTED_DIALOGS, encoded).apply();
        }
    }

    public Set<Long> getSelectedDialogIds() {
        if (!isGranted(Capability.SELECTED_CHATS)) {
            return Collections.emptySet();
        }
        Set<String> stored = preferences.getStringSet(SELECTED_DIALOGS, null);
        if (stored == null || stored.isEmpty()) {
            return Collections.emptySet();
        }
        Set<Long> result = new HashSet<>();
        for (String value : new HashSet<>(stored)) {
            try {
                result.add(Long.parseLong(value));
            } catch (NumberFormatException ignored) {
                // Ignore corrupted entries; never broaden access on parse failure.
            }
        }
        return Collections.unmodifiableSet(result);
    }

    public boolean canReadDialog(long dialogId) {
        return isGranted(Capability.SELECTED_CHATS)
                && dialogId != 0L
                && getSelectedDialogIds().contains(dialogId);
    }

    public void setProxyHunterDialogIds(Set<Long> dialogIds) {
        if (dialogIds == null || dialogIds.isEmpty()) {
            preferences.edit().remove(PROXY_HUNTER_DIALOGS).apply();
            return;
        }
        Set<String> encoded = new HashSet<>();
        for (Long id : dialogIds) {
            if (id != null && id != 0L) encoded.add(Long.toString(id));
        }
        if (encoded.isEmpty()) preferences.edit().remove(PROXY_HUNTER_DIALOGS).apply();
        else preferences.edit().putStringSet(PROXY_HUNTER_DIALOGS, encoded).apply();
    }

    public Set<Long> getProxyHunterDialogIds() {
        if (!isGranted(Capability.PROXY_HUNTER)) return Collections.emptySet();
        Set<String> stored = preferences.getStringSet(PROXY_HUNTER_DIALOGS, null);
        if (stored == null || stored.isEmpty()) return Collections.emptySet();
        Set<Long> result = new HashSet<>();
        for (String value : new HashSet<>(stored)) {
            try {
                result.add(Long.parseLong(value));
            } catch (NumberFormatException ignored) {
            }
        }
        return Collections.unmodifiableSet(result);
    }

    public boolean canScanDialog(long dialogId) {
        return dialogId != 0L && getProxyHunterDialogIds().contains(dialogId);
    }

    /** Revokes every assistant capability and clears all chat selections. */
    public void revokeAll() {
        preferences.edit().clear().apply();
    }
}
