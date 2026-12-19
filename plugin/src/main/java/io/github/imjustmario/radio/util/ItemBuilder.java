package io.github.imjustmario.radio.util;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Fluent Spigot 1.8.8 ItemStack builder. */
public final class ItemBuilder {

    private static final Material[] DISCS = {
            Material.RECORD_3, Material.RECORD_4, Material.RECORD_5, Material.RECORD_6,
            Material.RECORD_7, Material.RECORD_8, Material.RECORD_9, Material.RECORD_10,
            Material.RECORD_11, Material.RECORD_12
    };

    private final ItemStack stack;
    private final ItemMeta meta;

    private ItemBuilder(Material material, int amount, short data) {
        this.stack = new ItemStack(material, amount, data);
        this.meta = stack.getItemMeta();
    }

    public static ItemBuilder of(Material material) {
        return new ItemBuilder(material, 1, (short) 0);
    }

    public static ItemBuilder of(Material material, short data) {
        return new ItemBuilder(material, 1, data);
    }

    public static Material discForIndex(int index) {
        return DISCS[Math.floorMod(index, DISCS.length)];
    }

    public ItemBuilder amount(int amount) {
        stack.setAmount(Math.max(1, Math.min(64, amount)));
        return this;
    }

    public ItemBuilder data(short data) {
        stack.setDurability(data);
        return this;
    }

    public ItemBuilder name(String name) {
        if (meta != null) meta.setDisplayName(TextUtil.color(name));
        return this;
    }

    public ItemBuilder lore(String... lines) {
        return lore(Arrays.asList(lines));
    }

    public ItemBuilder lore(List<String> lines) {
        if (meta != null) {
            List<String> colored = new ArrayList<>(lines.size());
            for (String line : lines) colored.add(TextUtil.color(line));
            meta.setLore(colored);
        }
        return this;
    }

    public ItemBuilder glow(boolean glow) {
        if (meta != null && glow) {
            meta.addEnchant(Enchantment.DURABILITY, 1, true);
            meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
        }
        return this;
    }

    public ItemBuilder hideFlags() {
        if (meta != null) {
            meta.addItemFlags(
                    ItemFlag.HIDE_ATTRIBUTES,
                    ItemFlag.HIDE_POTION_EFFECTS,
                    ItemFlag.HIDE_ENCHANTS,
                    ItemFlag.HIDE_UNBREAKABLE
            );
        }
        return this;
    }

    public ItemStack build() {
        if (meta != null) {
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_POTION_EFFECTS);
            stack.setItemMeta(meta);
        }
        return stack;
    }
}
