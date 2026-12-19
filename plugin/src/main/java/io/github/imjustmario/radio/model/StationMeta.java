package io.github.imjustmario.radio.model;

import io.github.imjustmario.radio.util.ItemBuilder;
import java.util.Locale;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;

/** Display metadata for an FM station (frequency, name, description, accent color, icon disc). */
public record StationMeta(
        String frequency,
        String displayName,
        String description,
        ChatColor color,
        Material disc
) {

    private static final ChatColor[] DEFAULT_COLORS = {
            ChatColor.GOLD, ChatColor.AQUA, ChatColor.LIGHT_PURPLE, ChatColor.GREEN,
            ChatColor.YELLOW, ChatColor.RED, ChatColor.BLUE, ChatColor.DARK_AQUA
    };

    public static StationMeta forStation(String name, ConfigurationSection section) {
        int hash = Math.abs(name.hashCode());
        double defaultFreq = 88.1 + ((hash % 100) * 0.2);
        String freqStr = String.format(Locale.ROOT, "%.1f FM", defaultFreq);
        String defaultDisplay = capitalize(name.replace('_', ' ').replace('-', ' '));
        String defaultDesc = "Emisora en vivo 24/7";
        ChatColor defaultColor = DEFAULT_COLORS[hash % DEFAULT_COLORS.length];
        Material defaultDisc = ItemBuilder.discForIndex(hash);

        if ("main".equalsIgnoreCase(name)) {
            freqStr = "98.5 FM";
            defaultDisplay = "Radio Principal";
            defaultDesc = "Éxitos y música variada 24/7";
            defaultColor = ChatColor.GOLD;
            defaultDisc = Material.RECORD_3;
        }

        if (section == null) {
            return new StationMeta(freqStr, defaultDisplay, defaultDesc, defaultColor, defaultDisc);
        }

        String frequency = section.getString("frequency", freqStr);
        String displayName = section.getString("display-name", defaultDisplay);
        String description = section.getString("description", defaultDesc);
        ChatColor color = parseColor(section.getString("color"), defaultColor);
        Material disc = parseDisc(section.getString("disc"), defaultDisc);
        return new StationMeta(frequency, displayName, description, color, disc);
    }

    private static ChatColor parseColor(String raw, ChatColor fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        String trimmed = raw.trim();
        if (trimmed.length() == 2 && trimmed.charAt(0) == '&') {
            ChatColor c = ChatColor.getByChar(trimmed.charAt(1));
            return c != null && c.isColor() ? c : fallback;
        }
        try {
            ChatColor c = ChatColor.valueOf(trimmed.toUpperCase(Locale.ROOT));
            return c.isColor() ? c : fallback;
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }

    private static Material parseDisc(String raw, Material fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            return Material.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }

    private static String capitalize(String s) {
        if (s.isEmpty()) return s;
        StringBuilder out = new StringBuilder();
        boolean capNext = true;
        for (char c : s.toCharArray()) {
            if (Character.isWhitespace(c)) {
                capNext = true;
                out.append(c);
            } else if (capNext) {
                out.append(Character.toUpperCase(c));
                capNext = false;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
