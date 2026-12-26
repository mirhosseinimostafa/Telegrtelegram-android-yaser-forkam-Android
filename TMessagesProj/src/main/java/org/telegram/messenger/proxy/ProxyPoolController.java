package org.telegram.messenger.proxy;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.ai.ChatGPTAssistantPermissions;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.utils.proxy.ProxySettings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Connects authorized discovery, encrypted storage, native checks and activation. */
public final class ProxyPoolController {
    private static final long RESERVE_RECHECK_INTERVAL_MS = 2 * 60 * 1000L;
    private static final int MAX_CHECKS_PER_BATCH = 10;

    public interface CheckListener {
        void onCheckFinished(int checked, int healthy, int removed);
    }

    private static volatile ProxyPoolController instance;
    private final ProxyPoolRepository repository;
    private final ChatGPTAssistantPermissions permissions;
    private final ProxyPoolHunter hunter;
    private final Set<ProxySettings> checksInFlight = new HashSet<>();
    private final SharedPreferences modePreferences;

    private ProxyPoolController(Context context) {
        Context appContext = context.getApplicationContext();
        repository = new ProxyPoolRepository(appContext);
        permissions = new ChatGPTAssistantPermissions(appContext);
        hunter = new ProxyPoolHunter(appContext, this);
        modePreferences = appContext.getSharedPreferences("yaser_proxy_pool_mode", Context.MODE_PRIVATE);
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

    public int addCandidatesFromUserInput(String text) {
        List<TelegramProxyExtractor.Candidate> candidates = TelegramProxyExtractor.extract(text);
        int added = 0;
        for (TelegramProxyExtractor.Candidate candidate : candidates) {
            if (repository.addCandidate(candidate.settings, "user input")) added++;
        }
        return added;
    }

    /** Only text from a chat in the dedicated proxy-hunter allowlist is accepted. */
    public int ingestAuthorizedMessageText(long dialogId, String text, String sourceLabel) {
        if (!permissions.canScanDialog(dialogId)
                || !permissions.isGranted(ChatGPTAssistantPermissions.Capability.PROXY_HUNTER)) {
            return 0;
        }
        List<TelegramProxyExtractor.Candidate> candidates = TelegramProxyExtractor.extract(text);
        int added = 0;
        for (TelegramProxyExtractor.Candidate candidate : candidates) {
            if (repository.addCandidate(candidate.settings, sourceLabel)) added++;
        }
        return added;
    }

    public void checkPendingCandidates(CheckListener listener) {
        checkPendingCandidates(null, listener);
    }

    /** Tests up to ten new, failed or stale reserves; the active proxy can be excluded. */
    public void checkPendingCandidates(ProxySettings excluded, CheckListener listener) {
        List<ProxyPoolRepository.Entry> entries = repository.getEntries();
        long now = System.currentTimeMillis();
        ArrayList<ProxyPoolRepository.Entry> due = new ArrayList<>();
        for (ProxyPoolRepository.Entry entry : entries) {
            boolean stale = entry.checkedAt == 0L || now - entry.checkedAt >= RESERVE_RECHECK_INTERVAL_MS;
            if ((!entry.available || stale)
                    && (excluded == null || !excluded.equals(entry.settings))) {
                due.add(entry);
            }
        }
        Collections.sort(due, Comparator
                .comparing((ProxyPoolRepository.Entry entry) -> entry.available)
                .thenComparingLong(entry -> entry.checkedAt));

        ArrayList<ProxyPoolRepository.Entry> toCheck = new ArrayList<>();
        for (ProxyPoolRepository.Entry entry : due) {
            if (toCheck.size() >= MAX_CHECKS_PER_BATCH) break;
            if (beginCheck(entry.settings)) toCheck.add(entry);
        }
        if (toCheck.isEmpty()) {
            if (listener != null) listener.onCheckFinished(0, 0, 0);
            return;
        }

        final int[] remaining = {toCheck.size()};
        final int[] checked = {0};
        final int[] healthy = {0};
        final int[] removed = {0};
        for (ProxyPoolRepository.Entry entry : toCheck) {
            ConnectionsManager.getInstance(UserConfig.selectedAccount).checkProxy(entry.settings, time ->
                    AndroidUtilities.runOnUIThread(() -> {
                        endCheck(entry.settings);
                        boolean retained = repository.recordCheck(entry.settings, time);
                        checked[0]++;
                        if (time >= 0) healthy[0]++;
                        if (!retained) removed[0]++;
                        remaining[0]--;
                        if (remaining[0] == 0 && listener != null) {
                            listener.onCheckFinished(checked[0], healthy[0], removed[0]);
                        }
                    }));
        }
    }

    /** Activates the fastest already-tested candidate after an explicit user action or failover. */
    public boolean activateBestHealthyCandidate() {
        List<ProxyPoolRepository.Entry> entries = repository.getAvailableEntries();
        if (entries.isEmpty()) return false;

        ProxyPoolRepository.Entry best = entries.get(0);
        SharedPreferences.Editor editor = MessagesController.getGlobalMainSettings().edit();
        editor.putBoolean("proxy_enabled", true);
        best.settings.toSharedPreferences(editor);
        if (!editor.commit()) return false;

        modePreferences.edit().putBoolean("auto_enabled", true).apply();
        SharedConfig.currentProxy = new SharedConfig.ProxyInfo(best.settings);
        SharedConfig.currentProxy.available = true;
        SharedConfig.currentProxy.ping = best.pingMs;
        SharedConfig.currentProxy.availableCheckTime = SystemClock.elapsedRealtime();
        ConnectionsManager.setProxySettings(true, best.settings);
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.proxySettingsChanged);
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.proxyChangedByRotation);
        return true;
    }

    public void scanSelectedChats(ProxyPoolHunter.Listener listener) {
        hunter.scanSelectedChats(listener);
    }

    /** This allowlist is separate from the assistant's general chat-reading permission. */
    public void setSelectedChats(Set<Long> dialogIds, boolean enableHunter) {
        permissions.setProxyHunterDialogIds(dialogIds);
        permissions.setGranted(ChatGPTAssistantPermissions.Capability.PROXY_HUNTER,
                enableHunter && dialogIds != null && !dialogIds.isEmpty());
    }

    public Set<Long> getSelectedChats() {
        return permissions.getProxyHunterDialogIds();
    }

    public boolean isHunterEnabled() {
        return permissions.isGranted(ChatGPTAssistantPermissions.Capability.PROXY_HUNTER)
                && !permissions.getProxyHunterDialogIds().isEmpty();
    }

    public boolean isAutoEnabled() {
        return modePreferences.getBoolean("auto_enabled", false);
    }

    public void setAutoEnabled(boolean enabled) {
        modePreferences.edit().putBoolean("auto_enabled", enabled).apply();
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
