package org.telegram.messenger.proxy;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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
    // Maintain one active candidate plus a healthy reserve pool of up to fifteen.
    private static final int TARGET_HEALTHY_POOL_SIZE = 15;
    private static final String SOURCE_SET_KEY = "https_sources_v1";
    private static final int MAX_SOURCE_COUNT = 20;
    private static final int MAX_SOURCE_BYTES = 512 * 1024;
    private static final String[] DEFAULT_PUBLIC_SOURCES = {
            "https://raw.githubusercontent.com/tgmtproxy/telegram-mtproto-proxy-list/main/proxies.txt",
            "https://raw.githubusercontent.com/leshchenko1979/tgproxy/main/docs/proxies.txt",
            "https://raw.githubusercontent.com/ALIILAPRO/MTProtoProxy/main/mtproto.txt",
            "https://raw.githubusercontent.com/Surfboardv2ray/TGProto/main/proxies.txt",
            "https://raw.githubusercontent.com/V2RAYCONFIGSPOOL/TELEGRAM_PROXY_SUB/main/telegram_proxy_no5.txt",
            "https://raw.githubusercontent.com/SoliSpirit/mtproto/master/all_proxies.txt"
    };

    public interface CheckListener {
        void onCheckFinished(int checked, int healthy, int removed);
    }

    private static volatile ProxyPoolController instance;
    private final ProxyPoolRepository repository;
    private final ChatGPTAssistantPermissions permissions;
    private final ProxyPoolHunter hunter;
    private final Set<ProxySettings> checksInFlight = new HashSet<>();
    private final SharedPreferences modePreferences;
    private final SharedPreferences sourcePreferences;
    private final ExecutorService sourceExecutor = Executors.newSingleThreadExecutor();

    private ProxyPoolController(Context context) {
        Context appContext = context.getApplicationContext();
        repository = new ProxyPoolRepository(appContext);
        permissions = new ChatGPTAssistantPermissions(appContext);
        hunter = new ProxyPoolHunter(appContext, this);
        modePreferences = appContext.getSharedPreferences("yaser_proxy_pool_mode", Context.MODE_PRIVATE);
        sourcePreferences = appContext.getSharedPreferences("yaser_proxy_sources", Context.MODE_PRIVATE);
        seedDefaultSourcesIfNeeded();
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

    public interface SourceRefreshListener {
        void onFinished(int sourcesChecked, int candidatesAdded, int failedSources);
    }

    private void seedDefaultSourcesIfNeeded() {
        if (sourcePreferences.getBoolean("defaults_initialized", false)) return;
        Set<String> defaults = new HashSet<>();
        Collections.addAll(defaults, DEFAULT_PUBLIC_SOURCES);
        sourcePreferences.edit().putStringSet(SOURCE_SET_KEY, defaults)
                .putBoolean("defaults_initialized", true).apply();
    }

    public synchronized boolean addPublicSource(String sourceUrl) {
        if (sourceUrl == null || sourceUrl.trim().length() > 2048) return false;
        try {
            URI uri = new URI(sourceUrl.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getUserInfo() != null) return false;
            Set<String> sources = new HashSet<>(sourcePreferences.getStringSet(SOURCE_SET_KEY,
                    Collections.emptySet()));
            if (sources.contains(uri.toASCIIString())) return false;
            if (sources.size() >= MAX_SOURCE_COUNT) return false;
            sources.add(uri.toASCIIString());
            sourcePreferences.edit().putStringSet(SOURCE_SET_KEY, sources).apply();
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    public synchronized List<String> getPublicSources() {
        ArrayList<String> result = new ArrayList<>(sourcePreferences.getStringSet(
                SOURCE_SET_KEY, Collections.emptySet()));
        Collections.sort(result);
        return Collections.unmodifiableList(result);
    }

    public synchronized void clearPublicSources() {
        sourcePreferences.edit().remove(SOURCE_SET_KEY).apply();
    }

    /** Fetches only configured HTTPS text sources; content is parsed, never executed. */
    public void refreshPublicSources(SourceRefreshListener listener) {
        sourceExecutor.execute(() -> {
            int checked = 0;
            int added = 0;
            int failed = 0;
            for (String source : getPublicSources()) {
                HttpURLConnection connection = null;
                try {
                    connection = openSourceConnection(source);
                    connection.setInstanceFollowRedirects(false);
                    connection.setConnectTimeout(8000);
                    connection.setReadTimeout(10000);
                    connection.setRequestProperty("Accept", "text/plain, text/html, application/json");
                    int status = connection.getResponseCode();
                    if (status < 200 || status >= 300
                            || !"https".equalsIgnoreCase(connection.getURL().getProtocol())) {
                        failed++;
                        continue;
                    }
                    String contentType = connection.getContentType();
                    if (contentType != null && !(contentType.startsWith("text/")
                            || contentType.contains("json") || contentType.contains("octet-stream"))) {
                        failed++;
                        continue;
                    }
                    String text = readSourceText(connection.getInputStream())
                            .replace("&amp;", "&")
                            .replace("&#38;", "&")
                            .replace("&quot;", "\\\"");
                    for (TelegramProxyExtractor.Candidate candidate : TelegramProxyExtractor.extract(text)) {
                        if (repository.addCandidate(candidate.settings, source)) added++;
                    }
                    checked++;
                } catch (Exception ignored) {
                    failed++;
                } finally {
                    if (connection != null) connection.disconnect();
                }
            }
            final int finalChecked = checked;
            final int finalAdded = added;
            final int finalFailed = failed;
            AndroidUtilities.runOnUIThread(() -> {
                if (listener != null) listener.onFinished(finalChecked, finalAdded, finalFailed);
            });
        });
    }

    private static HttpURLConnection openSourceConnection(String source) throws Exception {
        Proxy javaProxy = Proxy.NO_PROXY;
        // Check the persisted toggle, not isProxyEnabled(): the latter also requires
        // a non-null currentProxy and could otherwise silently permit a direct fetch.
        boolean telegramProxyRequested = MessagesController.getGlobalMainSettings()
                .getBoolean("proxy_enabled", false);
        if (telegramProxyRequested) {
            SharedConfig.ProxyInfo active = SharedConfig.currentProxy;
            if (active == null || active.settings == null) {
                throw new IllegalStateException("Proxy is enabled but no active proxy is available; source refresh paused to avoid a direct connection.");
            }
            // Java URLConnection can safely reuse only an unauthenticated SOCKS5 proxy here.
            // Never silently bypass an authenticated SOCKS5 or MTProto proxy with a direct request.
            if (active.settings.getType() != ProxySettings.Type.SOCKS5
                    || !active.settings.getUser().isEmpty()
                    || !active.settings.getPassword().isEmpty()) {
                throw new IllegalStateException("Source refresh paused: the active proxy type requires a transport that preserves the configured proxy route.");
            }
            javaProxy = new Proxy(Proxy.Type.SOCKS,
                    new InetSocketAddress(active.settings.getAddress(), active.settings.getPort()));
        }
        return (HttpURLConnection) new URL(source).openConnection(javaProxy);
    }

    private static String readSourceText(InputStream input) throws Exception {
        try (InputStream stream = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int count;
            while ((count = stream.read(buffer)) != -1) {
                total += count;
                if (total > MAX_SOURCE_BYTES) throw new IllegalStateException("Source exceeds 512 KiB");
                output.write(buffer, 0, count);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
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
        int healthyCount = repository.getAvailableEntries().size();
        boolean needInitialCandidates = healthyCount < TARGET_HEALTHY_POOL_SIZE;
        ArrayList<ProxyPoolRepository.Entry> due = new ArrayList<>();
        for (ProxyPoolRepository.Entry entry : entries) {
            boolean staleHealthy = entry.available
                    && now - entry.checkedAt >= RESERVE_RECHECK_INTERVAL_MS;
            boolean firstTestNeeded = !entry.available && entry.checkedAt == 0L
                    && needInitialCandidates;
            boolean confirmFailure = !entry.available && entry.consecutiveFailures > 0;
            if ((staleHealthy || firstTestNeeded || confirmFailure)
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
        setAutoEnabled(false);
        repository.clearAutomaticPool();
    }

    private synchronized boolean beginCheck(ProxySettings settings) {
        return checksInFlight.add(settings);
    }

    private synchronized void endCheck(ProxySettings settings) {
        checksInFlight.remove(settings);
    }
}
