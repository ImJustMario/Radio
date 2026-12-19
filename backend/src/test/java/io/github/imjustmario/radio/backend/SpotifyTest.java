package io.github.imjustmario.radio.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SpotifyTest {

    @Test
    void parsesStandardIntlAndUriTargets() {
        Spotify.Target pl = Spotify.parseTarget("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=abc123");
        assertNotNull(pl);
        assertEquals("playlist", pl.type());
        assertEquals("37i9dQZF1DXcBWIGoYBM5M", pl.id());

        Spotify.Target intl = Spotify.parseTarget("https://open.spotify.com/intl-es/album/4aawyAB9vmqN3uQ7FjRGTy");
        assertNotNull(intl);
        assertEquals("album", intl.type());
        assertEquals("4aawyAB9vmqN3uQ7FjRGTy", intl.id());

        Spotify.Target uri = Spotify.parseTarget("spotify:track:3zOYmiNOuyDL0ClxJcEJ0T");
        assertNotNull(uri);
        assertEquals("track", uri.type());
        assertEquals("3zOYmiNOuyDL0ClxJcEJ0T", uri.id());

        assertNull(Spotify.parseTarget("https://youtube.com/watch?v=dQw4w9WgXcQ"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void jsonParserHandlesEscapesAndUnicode() {
        Map<String, Object> obj = (Map<String, Object>) Json.parse(
                "{\"a\":\"KAROL G,\\u00a0Judeline\",\"b\":[1,true,null,\"line\\nbreak\"]}"
        );
        assertEquals("KAROL G,\u00a0Judeline", obj.get("a"));
        List<Object> arr = (List<Object>) obj.get("b");
        assertEquals(1L, arr.get(0));
        assertEquals(true, arr.get(1));
        assertNull(arr.get(2));
        assertEquals("line\nbreak", arr.get(3));
    }

    @Test
    void parsesPlaylistEmbedHtml() throws Exception {
        String html = "<html><head></head><body><script id=\"__NEXT_DATA__\" type=\"application/json\">"
                + "{\"props\":{\"pageProps\":{\"state\":{\"data\":{\"entity\":{"
                + "\"type\":\"playlist\",\"name\":\"My Hits\","
                + "\"trackList\":["
                + "{\"title\":\"Song One\",\"subtitle\":\"Artist A,\\u00a0Artist B\",\"duration\":198840,\"uri\":\"spotify:track:1111111111111111\"},"
                + "{\"title\":\"Song Two\",\"subtitle\":\"Artist C\",\"duration\":210000,\"uri\":\"spotify:track:2222222222222222\"}"
                + "]}}}}}}</script></body></html>";

        Spotify.Collection col = Spotify.parseEmbedHtml(html);
        assertEquals("playlist", col.type());
        assertEquals("My Hits", col.name());
        assertEquals(2, col.tracks().size());
        assertEquals("Artist A, Artist B", col.tracks().get(0).artist());
        assertEquals("Song One", col.tracks().get(0).title());
        assertEquals("1111111111111111", col.tracks().get(0).id());
        assertEquals(198840L, col.tracks().get(0).durationMs());
    }

    @Test
    void parsesSingleTrackEmbedHtml() throws Exception {
        String html = "<script id=\"__NEXT_DATA__\" type=\"application/json\">"
                + "{\"props\":{\"pageProps\":{\"state\":{\"data\":{\"entity\":{"
                + "\"type\":\"track\",\"name\":\"Stop The Wedding!\","
                + "\"artists\":[{\"name\":\"Ashe\"}],"
                + "\"duration\":199460,\"uri\":\"spotify:track:3zOYmiNOuyDL0ClxJcEJ0T\""
                + "}}}}}}</script>";

        Spotify.Collection col = Spotify.parseEmbedHtml(html);
        assertEquals("track", col.type());
        assertEquals(1, col.tracks().size());
        assertEquals("Ashe", col.tracks().get(0).artist());
        assertEquals("Stop The Wedding!", col.tracks().get(0).title());
    }
}
