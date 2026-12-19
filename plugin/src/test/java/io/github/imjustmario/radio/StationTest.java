package io.github.imjustmario.radio;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.imjustmario.radio.model.Song;
import io.github.imjustmario.radio.model.Station;
import java.util.List;
import org.junit.jupiter.api.Test;

class StationTest {

    private static final long CHUNK = 1000;
    private static final Song A = new Song("s1", "A", "main", 3);
    private static final Song B = new Song("s2", "B", "main", 3);

    private static Station station() {
        Station s = new Station("main");
        s.songs.addAll(List.of(A, B));
        return s;
    }

    @Test
    void playsEachChunkOnceOnTime() {
        Station s = station();
        s.sync(true, "s1", 0, 10_000, CHUNK);
        assertEquals(0, s.due(10_000, CHUNK));
        assertEquals(-1, s.due(10_500, CHUNK));
        assertEquals(1, s.due(11_000, CHUNK));
        assertEquals(2, s.due(12_000, CHUNK));
        assertEquals(-1, s.due(13_000, CHUNK)); // past the end: waits for the backend's next song
    }

    @Test
    void joiningMidChunkWaitsForTheNextOne() {
        Station s = station();
        s.sync(true, "s1", 1500, 10_000, CHUNK);
        assertEquals(-1, s.due(10_000, CHUNK));
        assertEquals(2, s.due(10_500, CHUNK));
    }

    @Test
    void aLateMessageOnTheSameTimelineSkipsNothing() {
        Station s = station();
        s.sync(true, "s1", 0, 10_000, CHUNK);
        assertEquals(0, s.due(10_000, CHUNK));
        s.sync(true, "s1", 1003, 11_000, CHUNK); // arrives just after chunk 1 was due, before the tick
        assertEquals(1, s.due(11_000, CHUNK));
    }

    @Test
    void nextSongAnnouncedEarlyStartsOnTime() {
        Station s = station();
        s.sync(true, "s1", 0, 10_000, CHUNK);
        s.due(12_000, CHUNK);
        s.sync(true, "s2", -1000, 12_000, CHUNK);
        assertEquals(-1, s.due(12_500, CHUNK));
        assertEquals(0, s.due(13_000, CHUNK));
    }

    @Test
    void resumeAndStopRestartWhereTheBackendSays() {
        Station s = station();
        s.sync(true, "s1", 0, 0, CHUNK);
        s.due(0, CHUNK);
        s.sync(false, "s1", 1000, 500, CHUNK);
        assertEquals(-1, s.due(5000, CHUNK));
        s.sync(true, "s1", 1000, 9000, CHUNK);
        assertEquals(1, s.due(9000, CHUNK));
        s.sync(false, "s1", 0, 9500, CHUNK);
        s.sync(true, "s1", 0, 20_000, CHUNK);
        assertEquals(0, s.due(20_000, CHUNK));
    }
}
