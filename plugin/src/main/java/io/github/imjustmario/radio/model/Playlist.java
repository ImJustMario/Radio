package io.github.imjustmario.radio.model;

import java.util.ArrayList;
import java.util.List;

/** A player's personal ordered playlist of song IDs. */
public final class Playlist {

    private final String name;
    private final List<String> songIds;

    public Playlist(String name, List<String> songIds) {
        this.name = name;
        this.songIds = new ArrayList<>(songIds);
    }

    public String name() {
        return name;
    }

    public List<String> songIds() {
        return songIds;
    }

    public boolean contains(String songId) {
        return songIds.contains(songId);
    }

    public boolean add(String songId) {
        if (songIds.contains(songId)) return false;
        songIds.add(songId);
        return true;
    }

    public boolean remove(String songId) {
        return songIds.remove(songId);
    }

    public int size() {
        return songIds.size();
    }
}
