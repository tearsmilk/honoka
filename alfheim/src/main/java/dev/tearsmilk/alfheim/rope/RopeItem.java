package dev.tearsmilk.alfheim.rope;

import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/** Инструмент «Верёвка» / «Цепь» (метка в PDC). */
final class RopeItem {
    static final byte ROPE = 1;
    static final byte CHAIN = 2;
    private static NamespacedKey key;

    private RopeItem() {}

    static void init(Plugin plugin) { key = new NamespacedKey(plugin, "rope_tool"); }

    static ItemStack create(boolean chain) {
        ItemStack it = new ItemStack(chain ? Material.IRON_CHAIN : Material.LEAD);
        ItemMeta m = it.getItemMeta();
        m.displayName(Component.text(chain ? "Цепь" : "Верёвка", chain ? NamedTextColor.GRAY : NamedTextColor.GOLD)
                .decoration(TextDecoration.ITALIC, false));
        m.lore(List.of(
                line("ПКМ по блоку/физблоку — первый конец"),
                line("ПКМ по второму блоку/физблоку — натянуть"),
                line("ПКМ в воздух с концом — привязать к себе"),
                line("ПКМ в воздух — схватить свободный конец"),
                line("Колесо — длина, пробел/shift — отпустить"),
                line("Shift+ПКМ — снять ближайшую")));
        m.getPersistentDataContainer().set(key, PersistentDataType.BYTE, chain ? CHAIN : ROPE);
        it.setItemMeta(m);
        return it;
    }

    private static Component line(String s) {
        return Component.text(s, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false);
    }

    /** 0 — не инструмент, иначе {@link #ROPE} или {@link #CHAIN}. */
    static byte kind(ItemStack it) {
        if (it == null || key == null || !it.hasItemMeta()) return 0;
        Material t = it.getType();
        if (t != Material.LEAD && t != Material.IRON_CHAIN) return 0;
        Byte b = it.getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.BYTE);
        return b == null ? 0 : b;
    }
}
