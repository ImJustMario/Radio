package io.github.imjustmario.radio.model;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Metadata describing the dynamic <= 45 MB resource pack currently loaded on a player's client. */
public record LoadedPack(
        String hash,
        long bytes,
        Set<String> songIds,
        String label,
        int volumeIndex,
        int totalVolumes
) {

    public boolean contains(String songId) {
        return songId != null && songIds.contains(songId);
    }

    public static LoadedPack parse(String body, String label) {
        if (body == null || body.isBlank()) {
            return new LoadedPack("", 0L, Set.of(), label, 0, 1);
        }
        List<String> lines = body.lines().toList();
        String[] header = lines.get(0).split("\t");
        String hash = header.length >= 1 ? header[0].trim() : "";
        long bytes = 0L;
        int volIdx = 0;
        int totalVols = 1;
        try {
            if (header.length >= 2) bytes = Long.parseLong(header[1].trim());
            if (header.length >= 3) volIdx = Integer.parseInt(header[2].trim());
            if (header.length >= 4) totalVols = Math.max(1, Integer.parseInt(header[3].trim()));
        } catch (NumberFormatException ignored) {
            // keep defaults
        }
        Set<String> ids = new LinkedHashSet<>();
        if (lines.size() >= 2) {
            String csv = lines.get(1).trim();
            if (!csv.isEmpty() && !csv.equals("-")) {
                Arrays.stream(csv.split(","))
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .forEach(ids::add);
            }
        }
        return new LoadedPack(hash, bytes, ids, label, volIdx, totalVols);
    }
}
