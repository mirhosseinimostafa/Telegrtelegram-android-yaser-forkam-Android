package org.telegram.messenger.proxy;

import android.content.Context;

import org.telegram.messenger.AndroidUtilities;
import android.os.SystemClock;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.utils.proxy.ProxySettings;

/**
 * Foreground-only proxy runtime. Restores a previously verified automatic
 * proxy before app network work, scans authorized chats, checks the active
 * proxy each minute and checks reserve candidates in bounded batches.
 */
public final class ProxyPoolRuntime {
    private static final long ACTIVE_CHECK_INTERVAL_MS = 60_000L;
    private static final ProxyPoolRuntime INSTANCE = new ProxyPoolRuntime();

    private ProxyPoolController controller;
    private boolean foreground;
    private boolean activeCheckInFlight;
    private boolean hunterScanInFlight;
    private boolean sourceRefreshInFlight;
    private long lastSourceRefreshAt;
    private final Runnable monitorRunnable = this::runMonitor;

    private ProxyPoolRuntime() {
    }

    /** Must be called after native libraries load and before push/account network activity. */
    public static void preflightBeforeNetwork(Context context) {
        ProxyPoolRuntime runtime = INSTANCE;
        runtime.controller = ProxyPoolController.getInstance(context);
        SharedConfig.loadProxyList();

        if (!runtime.controller.isAutoEnabled() || !SharedConfig.isProxyEnabled()) return;
        SharedConfig.ProxyInfo active = SharedConfig.currentProxy;
        if (active == null) return;

        ProxyPoolRepository.Entry entry = runtime.controller.getRepository().findEntry(active.settings);
        // A current proxy not in the encrypted automatic pool is a manual user choice.
        if (entry == null) return;
        if (entry.available) {
            ConnectionsManager.setProxySettings(true, active.settings);
        } else {
            runtime.controller.activateBestHealthyCandidate();
        }
    }

    public static void onForeground(Context context) {
        ProxyPoolRuntime runtime = INSTANCE;
        runtime.controller = ProxyPoolController.getInstance(context);
        runtime.foreground = true;
        AndroidUtilities.cancelRunOnUIThread(runtime.monitorRunnable);
        AndroidUtilities.runOnUIThread(runtime.monitorRunnable);
    }

    public static void onBackground() {
        ProxyPoolRuntime runtime = INSTANCE;
        runtime.foreground = false;
        AndroidUtilities.cancelRunOnUIThread(runtime.monitorRunnable);
    }

    public static boolean isForeground() {
        return INSTANCE.foreground;
    }

    private void runMonitor() {
        if (!foreground || controller == null) return;

        // The hunter is independent of automatic proxy activation and runs only in foreground.
        boolean hunterEnabled = controller.isHunterEnabled();
        boolean autoEnabled = controller.isAutoEnabled();
        if (hunterEnabled && !hunterScanInFlight) {
            hunterScanInFlight = true;
            controller.scanSelectedChats((chats, messages, added) -> hunterScanInFlight = false);
        }
        long now = SystemClock.elapsedRealtime();
        if ((hunterEnabled || autoEnabled) && !sourceRefreshInFlight
                && now - lastSourceRefreshAt >= 15 * 60 * 1000L) {
            sourceRefreshInFlight = true;
            lastSourceRefreshAt = now;
            controller.refreshPublicSources((checked, added, failed) -> sourceRefreshInFlight = false);
        }
        if (!autoEnabled) {
            if (hunterEnabled || sourceRefreshInFlight) scheduleNext();
            return;
        }

        SharedConfig.loadProxyList();
        SharedConfig.ProxyInfo active = SharedConfig.currentProxy;
        ProxyPoolRepository.Entry activeEntry = active == null
                ? null : controller.getRepository().findEntry(active.settings);

        if (activeEntry == null || !SharedConfig.isProxyEnabled()) {
            // Respect a manual proxy selection or an explicit user disconnect.
            if (controller.isHunterEnabled()) scheduleNext();
            return;
        }
        if (activeCheckInFlight) {
            scheduleNext();
            return;
        }

        activeCheckInFlight = true;
        ProxySettings activeSettings = active.settings;
        ConnectionsManager.getInstance(UserConfig.selectedAccount).checkProxy(activeSettings, ping ->
                AndroidUtilities.runOnUIThread(() -> {
                    activeCheckInFlight = false;
                    if (!foreground) return;

                    controller.getRepository().recordCheck(activeSettings, ping);
                    if (ping < 0) {
                        // Fail over immediately, but only to a previously verified reserve.
                        controller.activateBestHealthyCandidate();
                    }

                    controller.checkPendingCandidates(activeSettings, (checked, healthy, removed) -> {
                        if (!foreground) return;
                        if (ping < 0 && !controller.getRepository().getAvailableEntries().isEmpty()) {
                            controller.activateBestHealthyCandidate();
                        }
                    });
                }));

        scheduleNext();
    }

    private void scheduleNext() {
        if (foreground) AndroidUtilities.runOnUIThread(monitorRunnable, ACTIVE_CHECK_INTERVAL_MS);
    }
}
