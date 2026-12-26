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
            "(?i)(?:https?://(?:t\\.me|telegram\\.me|telegram\\.dog)/(?:proxy|socks|webproxy)\\?[^\\s<>\\\"'|]+|tg://(?:proxy|socks|webproxy)\\?[^\\s<>\\\"'|]+|tg:(?:proxy|socks|webproxy)\\?[^\\s<>\\\"'|]+)");
    private static final String HOST_PATTERN = "((?:[A-Za-z0-9](?:[A-Za-z0-9.-]{0,251}[A-Za-z0-9])?|\\[[0-9a-f:]+\\]))";
    private static final Pattern SOCKS_URI = Pattern.compile(
            "(?i)(?<![A-Za-z0-9_./-])(?:socks5?://)?(?:([^:@\\s|]+):([^@\\s|]+)@)?" + HOST_PATTERN + ":(\\d{1,5})(?=$|[\\s,;|])");
    private static final Pattern HOST_PORT_AUTH = Pattern.compile(
            "(?i)(?<![A-Za-z0-9_./-])" + HOST_PATTERN + ":(\\d{1,5}):([^:\\s|]+):([^:\\s|]+)(?=$|[\\s,;|])");
    private static final Pattern HOST_PORT_SECRET = Pattern.compile(
            "(?i)(?<![A-Za-z0-9_./-])" + HOST_PATTERN + ":(\\d{1,5}):([A-Za-z0-9_-]{16,128})(?=$|[\\s,;|])");
    private static final Pattern HOST_PORT = Pattern.compile(
            "(?i)(?<![A-Za-z0-9_./-])" + HOST_PATTERN + ":(\\d{1,5})(?![:\\d])");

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

        Matcher socksUris = SOCKS_URI.matcher(text);
        while (socksUris.find()) {
            String host = normalizeHost(socksUris.group(3));
            int port = parsePort(socksUris.group(4));
            if (port <= 0) continue;
            ProxySettings settings = ProxySettings.builder()
                    .setType(ProxySettings.Type.SOCKS5)
                    .setAddress(host)
                    .setPort(port)
                    .setUser(socksUris.group(1) == null ? "" : socksUris.group(1))
                    .setPassword(socksUris.group(2) == null ? "" : socksUris.group(2))
                    .build();
            addIfValid(unique, settings, socksUris.group(), socksUris.start(), socksUris.end());
        }

        Matcher authenticated = HOST_PORT_AUTH.matcher(text);
        while (authenticated.find()) {
            String host = normalizeHost(authenticated.group(1));
            int port = parsePort(authenticated.group(2));
            if (port <= 0) continue;
            ProxySettings settings = ProxySettings.builder()
                    .setType(ProxySettings.Type.SOCKS5)
                    .setAddress(host)
                    .setPort(port)
                    .setUser(authenticated.group(3))
                    .setPassword(authenticated.group(4))
                    .build();
            addIfValid(unique, settings, authenticated.group(), authenticated.start(), authenticated.end());
        }

        Matcher mtproto = HOST_PORT_SECRET.matcher(text);
        while (mtproto.find()) {
            String host = normalizeHost(mtproto.group(1));
            int port = parsePort(mtproto.group(2));
            if (port <= 0) continue;
            ProxySettings settings = ProxySettings.builder()
                    .setType(ProxySettings.Type.MTPROTO)
                    .setAddress(host)
                    .setPort(port)
                    .setSecret(mtproto.group(3))
                    .build();
            addIfValid(unique, settings, mtproto.group(), mtproto.start(), mtproto.end());
        }

        Matcher hosts = HOST_PORT.matcher(text);
        while (hosts.find()) {
            String host = normalizeHost(hosts.group(1));
            int port = parsePort(hosts.group(2));
            if (port <= 0) continue;
            ProxySettings settings = ProxySettings.builder()
                    .setType(ProxySettings.Type.SOCKS5)
                    .setAddress(host)
                    .setPort(port)
                    .build();
            addIfValid(unique, settings, hosts.group(), hosts.start(), hosts.end());
        }
        return new ArrayList<>(unique.values());
    }

    private static String normalizeHost(String host) {
        if (host != null && host.startsWith("[") && host.endsWith("]")) {
            return host.substring(1, host.length() - 1);
        }
        return host == null ? "" : host;
    }

    private static int parsePort(String value) {
        try {
            int port = Integer.parseInt(value);
            return port >= 1 && port <= 65535 ? port : -1;
        } catch (Exception ignored) {
            return -1;
        }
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
