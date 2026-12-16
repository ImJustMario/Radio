package dev.radio;

/** A song as the backend lists it. */
record Song(String id, String title, String station, int chunks) {

    String key(int chunk) {
        return "radio:" + id + "." + chunk;
    }
}
