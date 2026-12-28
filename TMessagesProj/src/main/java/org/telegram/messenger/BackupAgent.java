package org.telegram.messenger;

import android.app.backup.BackupAgentHelper;

/**
 * Privacy-hardened backup agent.
 *
 * Authentication token preferences are intentionally excluded from Android
 * cloud/device backup. Telegram sessions remain managed by Telegram's normal
 * account storage and synchronization flow.
 */
public class BackupAgent extends BackupAgentHelper {

    @Override
    public void onCreate() {
        // No helpers are registered: saved_tokens and saved_tokens_login are
        // authentication material and must not be copied to backup storage.
    }

    /** Retained for source compatibility; there is no token backup to schedule. */
    public static void requestBackup() {
        // Intentionally no-op.
    }
}
