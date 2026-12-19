package io.github.imjustmario.radio.util;

import io.github.imjustmario.radio.model.Song;

/** Text color, truncation and progress bar formatting helpers. */
public final class TextUtil {

    private static final String COLOR_CODES = "0123456789AaBbCcDdEeFfKkLlMmNnOoRr";

    private TextUtil() {
    }

    public static String color(String s) {
        if (s == null) return "";
        char[] chars = s.toCharArray();
        for (int i = 0; i < chars.length - 1; i++) {
            if (chars[i] == '&' && COLOR_CODES.indexOf(chars[i + 1]) > -1) {
                chars[i] = '\u00A7';
                chars[i + 1] = Character.toLowerCase(chars[i + 1]);
            }
        }
        return new String(chars);
    }

    public static String progressBar(int elapsedSec, int totalSec, int bars) {
        return progressBar(elapsedSec, totalSec, bars, "&a");
    }

    public static String progressBar(int elapsedSec, int totalSec, int bars, String fillColor) {
        int safeBars = Math.max(1, bars);
        int safeTotal = Math.max(0, totalSec);
        int safeElapsed = safeTotal == 0 ? 0 : Math.min(safeTotal, Math.max(0, elapsedSec));
        int filled = safeTotal == 0 ? 0 : (int) Math.round((double) safeElapsed / safeTotal * safeBars);
        filled = Math.max(0, Math.min(safeBars, filled));

        StringBuilder bar = new StringBuilder(fillColor);
        for (int i = 0; i < filled; i++) bar.append('█');
        bar.append("&8");
        for (int i = filled; i < safeBars; i++) bar.append('░');
        bar.append(" &f").append(Song.formatTime(safeElapsed))
                .append("&7/&f").append(Song.formatTime(safeTotal));
        return color(bar.toString());
    }

    public static String truncate(String text, int maxLen) {
        if (text == null) return "";
        if (text.length() <= maxLen) return text;
        return text.substring(0, Math.max(0, maxLen - 1)) + "…";
    }
}
