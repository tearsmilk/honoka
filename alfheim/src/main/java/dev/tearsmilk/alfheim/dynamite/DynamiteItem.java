package dev.tearsmilk.alfheim.dynamite;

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

/** Динамитная шашка: снежок с моделью красной свечи (без ресурспака) и PDC-меткой. */
public final class DynamiteItem {
    static NamespacedKey KEY;
    private static final NamespacedKey MODEL = NamespacedKey.minecraft("red_candle");

    private DynamiteItem() {}

    static void init(Plugin plugin) { KEY = new NamespacedKey(plugin, "dynamite"); }

    public static ItemStack create(int amount) {
        ItemStack it = new ItemStack(Material.SNOWBALL, Math.max(1, Math.min(16, amount)));
        ItemMeta m = it.getItemMeta();
        m.setItemModel(MODEL);
        m.displayName(Component.text("Динамитная шашка", NamedTextColor.RED).decoration(TextDecoration.ITALIC, false));
        m.lore(List.of(
                Component.text("Бросай — взрывается при попадании", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                Component.text("Мощность: как 2 TNT", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false)));
        m.getPersistentDataContainer().set(KEY, PersistentDataType.BYTE, (byte) 1);
        it.setItemMeta(m);
        return it;
    }

    public static boolean is(ItemStack it) {
        if (it == null || it.getType() != Material.SNOWBALL || !it.hasItemMeta()) return false;
        return it.getItemMeta().getPersistentDataContainer().has(KEY, PersistentDataType.BYTE);
    }
}
