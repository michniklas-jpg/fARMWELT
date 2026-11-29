package de.farmwelt;

import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

/**
 * Anbindung an das Server-Resource-Pack (Item-Modelle und Menü-Hintergründe).
 * Mit "resource-pack: false" in der config.yml wird alles abgeschaltet.
 */
final class Pack {

    private static final String NS = "serverpack";

    private Pack() {
    }

    static boolean enabled(Plugin plugin) {
        return plugin.getConfig().getBoolean("resource-pack", true);
    }

    /** Hintergrundbild-Zeichen für ein Menü mit size Slots (Verschiebungen sind im Pack definiert). */
    static String glyphs(int size) {
        int rows = Math.max(1, Math.min(6, size / 9));
        return "\uF804" + (char) (0xE000 + rows - 1) + "\uF808\uF806\uF804\uF801";
    }

    /** Menü-Titel mit Hintergrundbild. Farbcodes des Titels werden entfernt (weiße Schrift auf dunklem Grund). */
    static String title(Plugin plugin, int size, String legacyTitle) {
        if (!enabled(plugin)) return legacyTitle;
        String plain = legacyTitle.replaceAll("\u00A7[0-9a-fk-orA-FK-OR]", "");
        return "\u00A7f" + glyphs(size) + "\u00A7f" + plain;
    }

    static void applyModel(Plugin plugin, ItemMeta meta, String name) {
        if (meta == null || !enabled(plugin)) return;
        NamespacedKey key = NamespacedKey.fromString(NS + ":" + name);
        if (key != null) meta.setItemModel(key);
    }

    /** Macht ein Füll-Item unsichtbar, damit das Hintergrundbild durchscheint. */
    static ItemStack hide(Plugin plugin, ItemStack item) {
        if (!enabled(plugin)) return item;
        ItemMeta meta = item.getItemMeta();
        applyModel(plugin, meta, "empty");
        if (meta != null) item.setItemMeta(meta);
        return item;
    }
}
