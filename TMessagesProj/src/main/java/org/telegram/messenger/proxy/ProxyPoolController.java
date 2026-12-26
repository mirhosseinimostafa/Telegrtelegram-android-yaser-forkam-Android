package org.telegram.messenger.proxy;

import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;\nimport org.telegram.messenger.ai.ChatGPTAssistantPermissions;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.utils.proxy.ProxySettings;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Connects message-text extraction, the persistent automatic pool, Telegram's
 * native proxy tester, and explicit activation of a tested candidate.
 *
 * This controller does not scan chats by itself: a caller must supply text
 * from chats the user has explicitly selected. It never downloads attachments.
 * All checks use Telegram's native proxy tester, not a TCP-port-only probe.
 */
public final class ProxyPoolController {
    public interface CheckListener {
        void onCheckFinished(int checked, int healthy, int removed);
    }

    private static volatile ProxyPoolController instance;
    private final ProxyPoolRepository repository;\n    private final ChatGPTAssistantPermissions permissions;
    private final Set<ProxySettings> checksInFlight = new HashSet<>();
    private final Context appContext;

    private ProxyPoolController(Context context) {
        appContext = context.getApplicationContext();
        repository = new ProxyPoolRepository(appContext);\n        permissions = new ChatGPTAssistantPermissions(appContext);
    }

    public static ProxyPoolController getInstance(Context context) {
        if (instance == null) {
            synchronized (ProxyPoolController.class) {
                if (instance == null) instance = new ProxyPoolController(context);
            }
        }
        return instance;
    }

    public ProxyPoolRepository getRepository() {
        return repository;
    }

    /** Parse text from a user-authorized message and queue valid candidates. */
    public int ingestAuthorizedMessageText(String text, String sourceLabel) {
        List<TelegramProxyExtractor.Candidate> candidates = TelegramProxyExtractor.extract(text);
        int added = 0;
        for (TelegramProxyExtractor.Candidate candidate : candidates) {
            if (repository.addCandidate(candidate.settings, sourceLabel)) added++;
        }
        return added;
    }

    /**
     * Runs the native Telegram proxy test on unchecked/failed candidates.
     * Invoke only while the app is foregrounded; this method does not schedule
     * background work or enable any proxy automatically.
     */
    public void checkPendingCandidates(CheckListener listener) {
        List<ProxyPoolRepository.Entry> entries = repository.getEntries();
        int[] remaining = {0};
        int[] checked = {0};
        int[] healthy = {0};
        int[] removed = {0};

        for (ProxyPoolRepository.Entry entry : entries) {
            if (entry.available || !beginCheck(entry.settings)) continue;
            remaining[0]++;
            int account = UserConfig.selectedAccount;
            ConnectionsManager.getInstance(account).checkProxy(entry.settings, time ->
                    AndroidUtilities.runOnUIThread(() -> {
                        endCheck(entry.settings);
                        boolean retained = repository.recordCheck(entry.settings, time);
                        checked[0]++;
                        if (time >= 0) healthy[0]++;
                        if (!retained) removed[0]++;
                        if (remaining[0] > 0) remaining[0]--;
                        if (remaining[0] == 0 && listener != null) {
                            listener.onCheckFinished(checked[0], healthy[0], removed[0]);
                        }
                    }));
        }
        if (remaining[0] == 0 && listener != null) {
            listener.onCheckFinished(0, 0, 0);
        }
    }

    /**
     * Activates the best already-tested automatic candidate after an explicit
     * user action. Manual proxy entries are not modified or deleted.
     */
    public boolean activateBestHealthyCandidate() {
        List<ProxyPoolRepository.Entry> entries = repository.getAvailableEntries();
        if (entries.isEmpty()) return false;

        ProxySettings selected = entries.get(0).settings;
        SharedPreferences.Editor editor = MessagesController.getGlobalMainSettings().edit();
        editor.putBoolean("proxy_enabled", true);
        selected.toSharedPreferences(editor);
        if (!editor.commit()) return false;

        SharedConfig.currentProxy = new SharedConfig.ProxyInfo(selected);
        SharedConfig.currentProxy.available = true;
        SharedConfig.currentProxy.ping = entries.get(0).pingMs;
        SharedConfig.currentProxy.availableCheckTime = android.os.SystemClock.elapsedRealtime();

        ConnectionsManager.setProxySettings(true, selected);
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.proxySettingsChanged);
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.proxyChangedByRotation);
        return true;
    }

    public void clearAutomaticPool() {
        repository.clearAutomaticPool();
    }

    private synchronized boolean beginCheck(ProxySettings settings) {
        return checksInFlight.add(settings);
    }

    private synchronized void endCheck(ProxySettings settings) {
        checksInFlight.remove(settings);
    }
}
