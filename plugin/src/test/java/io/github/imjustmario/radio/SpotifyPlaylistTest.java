package io.github.imjustmario.radio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.imjustmario.radio.model.SpotifyPlaylist;
import io.github.imjustmario.radio.model.SpotifyPlaylist.SpotifyTrack;
import org.junit.jupiter.api.Test;

class SpotifyPlaylistTest {

    @Test
    void detectsSpotifyUrls() {
        assertTrue(SpotifyPlaylist.isSpotifyUrl("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"));
        assertTrue(SpotifyPlaylist.isSpotifyUrl("https://open.spotify.com/intl-es/album/4aawyAB9vmqN3uQ7FjRGTy"));
        assertTrue(SpotifyPlaylist.isSpotifyUrl("https://spotify.link/abc123"));
        assertTrue(SpotifyPlaylist.isSpotifyUrl("spotify:track:3zOYmiNOuyDL0ClxJcEJ0T"));
        assertFalse(SpotifyPlaylist.isSpotifyUrl("https://youtu.be/dQw4w9WgXcQ"));
        assertFalse(SpotifyPlaylist.isSpotifyUrl("just a song name"));
    }

    @Test
    void parsesTsvAndEstimatesSize() {
        String tsv = "Today's Top Hits\tplaylist\n"
                + "id1\t200000\tArtist A\tSong One\n"
                + "id2\t950000\t\tLong Mix\n";
        SpotifyPlaylist pl = SpotifyPlaylist.parse(tsv);
        assertEquals("Today's Top Hits", pl.name());
        assertEquals("playlist", pl.type());
        assertEquals(2, pl.tracks().size());

        SpotifyTrack first = pl.tracks().get(0);
        assertEquals("Artist A - Song One", first.displayTitle());
        assertEquals(200, first.durationSeconds());
        assertFalse(first.isTooLong());
        assertTrue(first.estimatedBytes() > 1_000_000L);

        SpotifyTrack second = pl.tracks().get(1);
        assertEquals("Long Mix", second.displayTitle());
        assertTrue(second.isTooLong());
    }

    @Test
    void generatesValidStationSlugs() {
        assertEquals("mis-exitos-2026", SpotifyPlaylist.toStationSlug("¡Mis Éxitos 2026!"));
        assertEquals("this-is-bad-bunn", SpotifyPlaylist.toStationSlug("This Is Bad Bunny & Friends"));
        assertEquals("spotify", SpotifyPlaylist.toStationSlug("!!!"));
        assertTrue(SpotifyPlaylist.toStationSlug("Super Long Playlist Name Here").matches("[a-z0-9_-]{1,16}"));
    }
}
