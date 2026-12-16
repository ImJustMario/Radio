package dev.radio.backend;

/** A downloaded song: folder {@code id} holds its chunks; {@code source} is the link or search it came from. */
record Song(String id, String title, String source, String station, int chunks) {
}
