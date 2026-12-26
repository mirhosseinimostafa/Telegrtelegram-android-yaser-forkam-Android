package org.telegram.messenger.proxy;

import android.content.Context;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.utils.proxy.ProxySettings;

/**
 * Foreground-only automatic proxy runtime. Installs a previously verified
 * automatic proxy before Telegram's first application network activity,
 * monitors the active automatic proxy every minute, and refills/tests reserves.
 */
public final class ProxyPoolRuntime {
    private static final long ACTIVE_CHECK_INTERVAL_MS = 60_000L;
    private static final ProxyPoolRuntime INSTANCE = new ProxyPoolRuntime();

    private ProxyPoolController controller;
    private boolean foreground;
    private final Runnable monitorRunnable = this::runMonitor;

    private ProxyPoolRuntime() {
    }

    public static void preflightBeforeNetwork(Context context) {
        ProxyPoolRuntime runtime = INSTANCE;
        runtime.controller = ProxyPoolController.getInstance(context);
        SharedConfig.loadProxyList();

        if (!runtime.controller.isAutoEnabled()) return;

        SharedConfig.ProxyInfo active = SharedConfig.currentProxy;
        if (active != null) {
            ProxyPoolRepository.Entry entry = runtime.controller.getRepository().findEntry(active.settings);
            // A proxy not in the automatic pool is a manual user choice. Never override it.
            if (entry == null) return;
            if (entry.available && SharedConfig.isProxyEnabled()) {
                ConnectionsManager.setProxySettings(true, active.settings);
                return;
            }
        } else if (SharedConfig.isProxyEnabled()) {
            return;
        }

        // No manual proxy is selected. Restore the best previously verified automatic reserve.
        runtime.controller.activateBestHealthyCandidate();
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

    private void runMonitor() {
        if (!foreground || controller == null || !controller.isAutoEnabled()) return;

        SharedConfig.loadProxyList();
        SharedConfig.ProxyInfo active = SharedConfig.currentProxy;
        ProxyPoolRepository.Entry activeEntry = active == null
                ? null : controller.getRepository().findEntry(active.settings);

        if (activeEntry == null || !SharedConfig.isProxyEnabled()) {
            // Respect a manual proxy selection or an explicit user disconnect.
            scheduleNext();
            return;
        }

        ProxySettings activeSettings = active.settings;
        ConnectionsManager.getInstance(UserConfig.selectedAccount).checkProxy(activeSettings, ping ->
                AndroidUtilities.runOnUIThread(() -> {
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
        if (foreground) {
            AndroidUtilities.runOnUIThread(monitorRunnable, ACTIVE_CHECK_INTERVAL_MS);
        }
    }
}
