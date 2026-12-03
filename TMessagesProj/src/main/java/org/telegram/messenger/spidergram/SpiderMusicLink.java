package org.telegram.messenger.spidergram;

import java.net.URI;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Only compares service identifiers. Never follows or requests an external URL. */
public final class SpiderMusicLink {
    private static final Pattern URL = Pattern.compile("(?i)https?://[^\\s<>\\u00ab\\u00bb\"']{1,1000}");
    private static final Pattern VIDEO_ID = Pattern.compile("[A-Za-z0-9_-]{11}");
    private static final Pattern SPOTIFY_ID = Pattern.compile("[A-Za-z0-9]{22}");
    private static final Pattern YANDEX_ID = Pattern.compile("[0-9]{1,20}");

    private SpiderMusicLink() {}

    public static Set<String> inText(CharSequence text, int limit) {
        Set<String> keys = new LinkedHashSet<>();
        if (text == null || limit <= 0) return keys;
        Matcher matcher = URL.matcher(text);
        while (matcher.find() && keys.size() < limit) {
            String result = key(matcher.group());
            if (result != null) keys.add(result);
        }
        return keys;
    }

    public static String key(String url) {
        if (url == null || url.length() > 1008) return null;
        url = url.trim();
        while (!url.isEmpty() && ".,;:!?)]}".indexOf(url.charAt(url.length() - 1)) >= 0) {
            url = url.substring(0, url.length() - 1);
        }
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null || uri.getRawUserInfo() != null || uri.getPort() != -1) return null;
            if (!scheme.equalsIgnoreCase("https") && !scheme.equalsIgnoreCase("http")) return null;
            host = host.toLowerCase(Locale.ROOT);
            String[] path = uri.getRawPath().split("/");
            if (host.equals("youtu.be")) {
                return path.length == 2 ? id("yt:", VIDEO_ID, path[1]) : null;
            }
            if (host.equals("youtube.com") || host.equals("www.youtube.com") ||
                    host.equals("m.youtube.com") || host.equals("music.youtube.com")) {
                if (path.length == 2 && path[1].equals("watch")) return id("yt:", VIDEO_ID, query(uri.getRawQuery(), "v"));
                if (path.length == 3 && (path[1].equals("shorts") || path[1].equals("live") ||
                        path[1].equals("embed"))) return id("yt:", VIDEO_ID, path[2]);
                return null;
            }
            if (host.equals("open.spotify.com")) {
                int i = path.length > 1 && (path[1].matches("intl-[a-zA-Z-]{2,12}") || path[1].equals("embed")) ? 2 : 1;
                return path.length == i + 2 && path[i].equals("track") ? id("sp:", SPOTIFY_ID, path[i + 1]) : null;
            }
            if (host.equals("music.yandex.ru") || host.equals("music.yandex.com") ||
                    host.equals("music.yandex.kz") || host.equals("music.yandex.by")) {
                if (path.length == 3 && path[1].equals("track")) return id("ya:", YANDEX_ID, path[2]);
                if (path.length == 5 && path[1].equals("album") && path[3].equals("track") &&
                        YANDEX_ID.matcher(path[2]).matches()) return id("ya:", YANDEX_ID, path[4]);
            }
        } catch (IllegalArgumentException ignored) {
            // Invalid or malformed URL; leave it to the ordinary link handler.
        }
        return null;
    }

    /** Only the public video identifier is copied into the bot's draft. */
    public static String youtubeBotDraft(String url) {
        String key = key(url);
        return key != null && key.startsWith("yt:") ? "https://www.youtube.com/watch?v=" + key.substring(3) : null;
    }

    private static String query(String query, String name) {
        if (query == null) return null;
        String found = null;
        for (String part : query.split("&")) {
            int split = part.indexOf('=');
            if (split > 0 && part.substring(0, split).equals(name)) {
                if (found != null) return null;
                found = part.substring(split + 1);
            }
        }
        return found;
    }

    private static String id(String prefix, Pattern pattern, String value) {
        return value != null && pattern.matcher(value).matches() ? prefix + value : null;
    }
}
