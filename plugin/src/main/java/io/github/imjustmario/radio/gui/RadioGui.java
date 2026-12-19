package io.github.imjustmario.radio.gui;

import io.github.imjustmario.radio.manager.RadioManager;
import io.github.imjustmario.radio.util.ItemBuilder;
import io.github.imjustmario.radio.util.TextUtil;
import fr.mrmicky.fastinv.FastInv;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** Base class for all auto-refreshing Radio menus. */
public abstract class RadioGui extends FastInv {

    protected static final int[] INNER_SLOTS = {
            10, 11, 12, 13, 14, 15, 16,
            19, 20, 21, 22, 23, 24, 25,
            28, 29, 30, 31, 32, 33, 34,
            37, 38, 39, 40, 41, 42, 43
    };

    protected final RadioManager manager;
    protected final Player viewer;

    protected RadioGui(int size, String title, RadioManager manager, Player viewer) {
        super(size, clampTitle(TextUtil.color(title)));
        this.manager = manager;
        this.viewer = viewer;
    }

    /** Minecraft 1.8.8 rejects inventory titles longer than 32 characters. */
    private static String clampTitle(String colored) {
        if (colored == null) return "";
        if (colored.length() <= 32) return colored;
        String cut = colored.substring(0, 32);
        if (cut.endsWith("\u00A7")) {
            cut = cut.substring(0, 31);
        }
        return cut;
    }

    /** Re-renders dynamic items; called every second while this GUI is open. */
    public abstract void refresh();

    protected void fillBorders() {
        ItemStack dark = ItemBuilder.of(Material.STAINED_GLASS_PANE, (short) 15).name(" ").build();
        ItemStack accent = ItemBuilder.of(Material.STAINED_GLASS_PANE, (short) 7).name(" ").build();
        int size = getInventory().getSize();
        int rows = size / 9;
        for (int i = 0; i < size; i++) {
            int row = i / 9;
            int col = i % 9;
            if (row == 0 || row == rows - 1 || col == 0 || col == 8) {
                setItem(i, (row == 0 || row == rows - 1) && (col == 0 || col == 8) ? accent : dark);
            }
        }
    }

    protected void fillBackground() {
        ItemStack dark = ItemBuilder.of(Material.STAINED_GLASS_PANE, (short) 15).name(" ").build();
        for (int i = 0; i < getInventory().getSize(); i++) {
            setItem(i, dark);
        }
    }

    protected void clearInnerSlots() {
        for (int slot : INNER_SLOTS) {
            removeItem(slot);
        }
    }

    protected void playClick() {
        viewer.playSound(viewer.getLocation(), Sound.CLICK, 0.7f, 1.1f);
    }

    protected void playSuccess() {
        viewer.playSound(viewer.getLocation(), Sound.NOTE_PLING, 0.9f, 1.4f);
    }

    protected void playError() {
        viewer.playSound(viewer.getLocation(), Sound.NOTE_BASS, 0.8f, 0.8f);
    }
}
