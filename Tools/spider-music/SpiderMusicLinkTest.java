package org.telegram.messenger.spidergram;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Objects;

public final class SpiderMusicLinkTest {
    private static final String VIDEO = "dQw4w9WgXcQ";
    private static final String SONG = "4cOdK2wGLETKBW3PvgPWqT";
    private static int cases;
    private static void equal(Object expected, Object actual) {
        cases++;
        if (!Objects.equals(expected, actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }

    public static void main(String[] args) {
        equal("yt:" + VIDEO, SpiderMusicLink.key("https://music.youtube.com/watch?v=" + VIDEO + "&si=x"));
        equal("yt:" + VIDEO, SpiderMusicLink.key("https://youtu.be/" + VIDEO + "?t=30"));
        equal("yt:" + VIDEO, SpiderMusicLink.key("HTTPS://WWW.YOUTUBE.COM/shorts/" + VIDEO + ")"));
        equal("yt:" + VIDEO, SpiderMusicLink.key("https://www.youtube.com/live/" + VIDEO));
        equal("yt:" + VIDEO, SpiderMusicLink.key("https://www.youtube.com/embed/" + VIDEO));
        equal(null, SpiderMusicLink.key("https://www.youtube.com/watch?v=" + VIDEO + "&v=" + VIDEO));
        equal(null, SpiderMusicLink.key("https://www.youtube.com/watch?list=" + VIDEO));
        equal(null, SpiderMusicLink.key("https://youtube.com.example.org/watch?v=" + VIDEO));
        equal(null, SpiderMusicLink.key("https://example.org@youtu.be/" + VIDEO));
        equal(null, SpiderMusicLink.key("https://youtu.be:8080/" + VIDEO));
        equal(null, SpiderMusicLink.key("https://youtu.be/AAAA"));
        equal(null, SpiderMusicLink.key("ftp://youtu.be/" + VIDEO));
        equal(null, SpiderMusicLink.key("https://youtu.be/" + VIDEO + "/more"));
        equal("sp:" + SONG, SpiderMusicLink.key("https://open.spotify.com/track/" + SONG));
        equal("sp:" + SONG, SpiderMusicLink.key("https://open.spotify.com/intl-en/track/" + SONG + "?si=abc"));
        equal("sp:" + SONG, SpiderMusicLink.key("https://open.spotify.com/embed/track/" + SONG));
        equal(null, SpiderMusicLink.key("https://open.spotify.com/album/" + SONG));
        equal(null, SpiderMusicLink.key("https://spotify.link/" + SONG));
        equal(null, SpiderMusicLink.key("https://open.spotify.com/track/short"));
        equal("ya:202", SpiderMusicLink.key("https://music.yandex.ru/album/44/track/202?utm_source=copy"));
        equal("ya:202", SpiderMusicLink.key("https://music.yandex.ru/track/202"));
        equal("ya:202", SpiderMusicLink.key("https://music.yandex.kz/album/45/track/202"));
        equal(null, SpiderMusicLink.key("https://music.yandex.ru/album/202"));
        equal(null, SpiderMusicLink.key("https://music.yandex.ru/album/word/track/202"));
        equal(null, SpiderMusicLink.key("https://music.yandex.ru/track/not-an-id"));
        equal(null, SpiderMusicLink.key("https://music.yandex.ru/track/%32%30%32"));
        equal(null, SpiderMusicLink.key("https://music.yandex.ru/track/ 202"));
        equal(null, SpiderMusicLink.key(null));
        equal(null, SpiderMusicLink.key("No URL"));

        equal("https://www.youtube.com/watch?v=" + VIDEO, SpiderMusicLink.youtubeBotDraft(
            "https://music.youtube.com/watch?v=" + VIDEO + "&si=private-parameter&list=PLx"));
        equal("https://www.youtube.com/watch?v=" + VIDEO, SpiderMusicLink.youtubeBotDraft("https://youtu.be/" + VIDEO + "?t=30"));
        equal(null, SpiderMusicLink.youtubeBotDraft("https://open.spotify.com/track/" + SONG));
        equal(null, SpiderMusicLink.youtubeBotDraft("https://music.yandex.ru/track/202"));
        equal(null, SpiderMusicLink.youtubeBotDraft("https://youtube.com.example.org/watch?v=" + VIDEO));
        equal(null, SpiderMusicLink.youtubeBotDraft("https://youtu.be/" + VIDEO + "/extra"));
        equal(null, SpiderMusicLink.youtubeBotDraft(null));

        String text = "Аудио (https://youtu.be/" + VIDEO + "?si=a), ещё https://youtube.com/watch?v=" +
            VIDEO + " или «https://music.yandex.ru/track/202», либо https://open.spotify.com/track/" + SONG;
        equal(new LinkedHashSet<>(Arrays.asList("yt:" + VIDEO, "ya:202", "sp:" + SONG)), SpiderMusicLink.inText(text, 8));
        equal(new LinkedHashSet<>(Arrays.asList("yt:" + VIDEO, "ya:202")), SpiderMusicLink.inText(text, 2));
        equal(new LinkedHashSet<>(), SpiderMusicLink.inText(text, 0));
        System.out.println("SpiderMusicLink: passed " + cases + " link matching cases");
    }
}
