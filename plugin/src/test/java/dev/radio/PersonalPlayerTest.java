package dev.radio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.radio.model.PersonalPlayer;
import dev.radio.model.Song;
import dev.radio.util.TextUtil;
import java.util.List;
import org.junit.jupiter.api.Test;

class PersonalPlayerTest {

    private static final long CHUNK = 1000L;
    private static final Song A = new Song("s1", "Track A", "main", 2);
    private static final Song B = new Song("s2", "Track B", "main", 2);
    private static final Song C = new Song("s3", "Track C", "main", 2);

    @Test
    void advancesAcrossPlaylistAndWraps() {
        PersonalPlayer pp = new PersonalPlayer("Mix", List.of(A, B), 0, 0L);
        assertEquals(0, pp.due(0L, CHUNK));
        assertEquals(1, pp.due(1000L, CHUNK));
        // Song A ended (2 chunks) -> auto-advances to B chunk 0
        assertEquals(0, pp.due(2000L, CHUNK));
        assertEquals(B, pp.currentSong());
        assertEquals(1, pp.due(3000L, CHUNK));
        // Wraps back to A
        assertEquals(0, pp.due(4000L, CHUNK));
        assertEquals(A, pp.currentSong());
    }

    @Test
    void singleTrackStopsWhenNotLoopingAndRepeatsWhenLooping() {
        PersonalPlayer pp = new PersonalPlayer("Single", List.of(A), 0, 0L);
        assertEquals(0, pp.due(0L, CHUNK));
        assertEquals(1, pp.due(1000L, CHUNK));
        assertEquals(-1, pp.due(2000L, CHUNK));
        assertTrue(pp.finished);
        assertFalse(pp.playing);

        PersonalPlayer looping = new PersonalPlayer("Loop", List.of(A), 0, 0L);
        looping.loop = true;
        assertEquals(0, looping.due(0L, CHUNK));
        assertEquals(1, looping.due(1000L, CHUNK));
        assertEquals(0, looping.due(2000L, CHUNK));
        assertEquals(A, looping.currentSong());
    }

    @Test
    void shufflePicksDifferentTrackWhenPossible() {
        PersonalPlayer pp = new PersonalPlayer("Shuffle", List.of(A, B, C), 0, 0L);
        pp.shuffle = true;
        for (int i = 0; i < 100; i++) {
            int before = pp.currentIndex;
            pp.skip(i * 1000L, 1);
            assertNotEquals(before, pp.currentIndex);
        }
    }

    @Test
    void pauseAndResumePreserveChunk() {
        PersonalPlayer pp = new PersonalPlayer("Pause", List.of(A, B), 0, 0L);
        assertEquals(0, pp.due(0L, CHUNK));
        pp.pause(500L, CHUNK);
        assertEquals(-1, pp.due(5000L, CHUNK));
        assertEquals(1, pp.nextChunk);
        pp.play(10_000L, CHUNK);
        assertEquals(1, pp.due(10_000L, CHUNK));
    }

    @Test
    void formatsTimeAndProgressBar() {
        assertEquals("0:00", Song.formatTime(-5));
        assertEquals("0:09", Song.formatTime(9));
        assertEquals("3:05", Song.formatTime(185));
        String bar = TextUtil.progressBar(30, 60, 10, "&a");
        assertTrue(bar.contains("█████"));
        assertTrue(bar.contains("░░░░░"));
        assertTrue(bar.contains("0:30"));
        assertTrue(bar.contains("1:00"));
    }
}
