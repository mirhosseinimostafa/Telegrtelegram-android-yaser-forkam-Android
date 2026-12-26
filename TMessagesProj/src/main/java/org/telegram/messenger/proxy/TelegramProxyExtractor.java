package org.telegram.messenger.proxy;

import android.net.Uri;

import org.telegram.utils.proxy.ProxySettings;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts candidate Telegram proxy definitions from message text.
 *
 * This class only parses text. It never downloads or executes attached files,
 * contacts candidate hosts, or enables a proxy. Callers must run the normal
 * Telegram proxy health check before adding a result to the trusted pool.
 */
public final class TelegramProxyExtractor {
    private static final Pattern TELEGRAM_LINK = Pattern.compile(
            "(?i)(?:https?://(?:t\\.me|telegram\\.me|telegram\\.dog)/(?:proxy|socks|webproxy)\\?[^\\s<>\\\"']+|tg://(?:proxy|socks|webproxy)\\?[^\\s<>\\\"']+|tg:(?:proxy|socks|webproxy)\\?[^\\s<>\\\"']+)");
    private static final Pattern HOST_PORT = Pattern.compile(
            "(?i)(?<![A-Za-z0-9_./-])((?:[A-Za-z0-9](?:[A-Za-z0-9.-]{0,251}[A-Za-z0-9])?|\\[[0-9a-f:]+\\])):(\\d{1,5})(?!\\d)");

    public static final class Candidate {
        public final ProxySettings settings;
        public final String matchedText;
        public final int start;
        public final int end;

        private Candidate(ProxySettings settings, String matchedText, int start, int end) {
            this.settings = settings;
            this.matchedText = matchedText;
            this.start = start;
            this.end = end;
        }
    }

    private TelegramProxyExtractor() {}

    /**
     * Extracts supported Telegram proxy links and plain host:port SOCKS5
     * candidates. Results are deduplicated while preserving message order.
     */
    public static List<Candidate> extract(String text) {
        if (text == null || text.isEmpty()) {
            return new ArrayList<>();
        }

        Map<ProxySettings, Candidate> unique = new LinkedHashMap<>();

        Matcher links = TELEGRAM_LINK.matcher(text);
        while (links.find()) {
            String raw = trimTrailingPunctuation(links.group());
            ProxySettings settings = ProxySettings.fromUri(Uri.parse(raw));
            addIfValid(unique, settings, raw, links.start(), links.start() + raw.length());
        }

        Matcher hosts = HOST_PORT.matcher(text);
        while (hosts.find()) {
            String host = hosts.group(1);
            if (host.startsWith("[") && host.endsWith("]")) {
                host = host.substring(1, host.length() - 1);
            }
            int port;
            try {
                port = Integer.parseInt(hosts.group(2));
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (port < 1 || port > 65535) {
                continue;
            }
            ProxySettings settings = ProxySettings.builder()
                    .setType(ProxySettings.Type.SOCKS5)
                    .setAddress(host)
                    .setPort(port)
                    .build();
            if (settings.isValid()) {
                addIfValid(unique, settings, hosts.group(), hosts.start(), hosts.end());
            }
        }
        return new ArrayList<>(unique.values());
    }

    private static void addIfValid(Map<ProxySettings, Candidate> unique,
                                   ProxySettings settings, String matched,
                                   int start, int end) {
        if (settings != null && settings.isValid() && !unique.containsKey(settings)) {
            unique.put(settings, new Candidate(settings, matched, start, end));
        }
    }

    private static String trimTrailingPunctuation(String value) {
        int end = value.length();
        while (end > 0) {
            char c = value.charAt(end - 1);
            if (c == '.' || c == ',' || c == ';' || c == ')' || c == ']' || c == '}' || c == '!' || c == '?') {
                end--;
            } else {
                break;
            }
        }
        return value.substring(0, end);
    }
}
