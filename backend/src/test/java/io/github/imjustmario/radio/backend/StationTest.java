package io.github.imjustmario.radio.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class StationTest {

    private static final Song A = new Song("s1", "A", "", "main", 3);
    private static final Song B = new Song("s2", "B", "", "main", 3);
    private static final Song C = new Song("s3", "C", "", "main", 3);

    private static Station station(List<Song> songs) {
        Station s = new Station("main", 1000, 0);
        s.setSongs(songs, 0);
        return s;
    }

    @Test
    void advancesGaplesslyInOrderAndWraps() {
        Station s = station(List.of(A, B));
        assertFalse(s.update(1999 - Station.LEAD_MS));
        assertTrue(s.update(3000 - Station.LEAD_MS));
        assertEquals(1, s.current);
        assertEquals(3000, s.startedAt); // starts right when A's last chunk ends
        assertTrue(s.update(6000));
        assertEquals(0, s.current);
        s.skip(6000, -1);
        assertEquals(1, s.current);
    }

    @Test
    void loopRepeatsTheSong() {
        Station s = station(List.of(A, B));
        s.loop = true;
        assertTrue(s.update(3000));
        assertEquals(0, s.current);
    }

    @Test
    void shuffleNeverPicksTheSameSong() {
        Station s = station(List.of(A, B, C));
        s.shuffle = true;
        for (int i = 0; i < 200; i++) {
            int before = s.current;
            s.skip(0, 1);
            assertNotEquals(before, s.current);
        }
    }

    @Test
    void skipWaitsForTheChunkPlayingNow() {
        Station s = station(List.of(A, B));
        s.skip(1500, 1);
        assertEquals(2000, s.startedAt);
    }

    @Test
    void pauseResumesAfterTheChunkThatWasPlaying() {
        Station s = station(List.of(A, B));
        s.pause(1500); // chunk 1 is sounding and still finishes
        assertEquals(2000, s.position(99_000));
        s.play(10_000);
        assertEquals(2000, s.position(10_000));
        s.stop();
        assertEquals(0, s.position(20_000));
    }

    @Test
    void newListKeepsThePlayingSong() {
        Station s = station(List.of(A, B));
        s.playSong(0, 1);
        s.setSongs(List.of(C, A, B), 500); // a song added before it
        assertEquals(2, s.current);
        assertEquals(1000, s.startedAt);

        s.setSongs(List.of(C, A), 700); // the playing song removed
        assertEquals(0, s.current);
        assertEquals(700, s.startedAt);
    }

    @Test
    void queuePlaysInFifoOrderOnEndAndSkip() {
        Station s = station(List.of(A, B, C));
        assertTrue(s.enqueue("s3"));
        assertTrue(s.enqueue("s1"));
        assertFalse(s.enqueue("s3")); // duplicate ignored

        assertTrue(s.update(3000));
        assertEquals(2, s.current); // C plays first
        assertEquals(List.of("s1"), s.queue);

        s.skip(4000, 1);
        assertEquals(0, s.current); // A plays next
        assertTrue(s.queue.isEmpty());
    }

    @Test
    void loopRepeatsBeforePoppingQueue() {
        Station s = station(List.of(A, B, C));
        s.loop = true;
        s.enqueue("s3");
        assertTrue(s.update(3000));
        assertEquals(0, s.current);
        assertEquals(List.of("s3"), s.queue);
    }

    @Test
    void setSongsPrunesDeletedSongsFromQueue() {
        Station s = station(List.of(A, B, C));
        s.enqueue("s2");
        s.enqueue("s3");
        s.setSongs(List.of(A, C), 500);
        assertEquals(List.of("s3"), s.queue);
        s.clearQueue();
        assertTrue(s.queue.isEmpty());
    }
}
