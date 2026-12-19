package io.github.imjustmario.radio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.imjustmario.radio.model.LoadedPack;
import org.junit.jupiter.api.Test;

class LoadedPackTest {

    @Test
    void parsesPackResponseWithVolumesAndSongIds() {
        String body = "0123456789abcdef0123456789abcdef01234567\t12345678\t1\t3\ns1,s4,s7\n";
        LoadedPack lp = LoadedPack.parse(body, "Main Vol.2");
        assertEquals("0123456789abcdef0123456789abcdef01234567", lp.hash());
        assertEquals(12345678L, lp.bytes());
        assertEquals(1, lp.volumeIndex());
        assertEquals(3, lp.totalVolumes());
        assertTrue(lp.contains("s4"));
        assertFalse(lp.contains("s2"));
    }

    @Test
    void parsesEmptySongListSafely() {
        LoadedPack lp = LoadedPack.parse("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\t0\t0\t1\n-\n", "Empty");
        assertTrue(lp.songIds().isEmpty());
        assertFalse(lp.contains("s1"));
    }
}
