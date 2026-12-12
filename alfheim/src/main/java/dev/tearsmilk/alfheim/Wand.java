package dev.tearsmilk.alfheim;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** Посох Альвхейма: оживляет блоки и бьёт ударной волной. */
public final class Wand {
    static NamespacedKey KEY;

    private Wand() {}

    static void init(Alfheim plugin) { KEY = new NamespacedKey(plugin, "wand"); }

    public static ItemStack create() {
        ItemStack it = new ItemStack(Material.BLAZE_ROD);
        ItemMeta m = it.getItemMeta();
        m.displayName(Component.text("Посох Альвхейма", NamedTextColor.LIGHT_PURPLE).decoration(TextDecoration.ITALIC, false));
        m.lore(List.of(
                line("ПКМ по блоку — оживить и схватить"),
                line("Shift+ПКМ — оживить 3×3×3"),
                line("ЛКМ — ударная волна"),
                line("ЛКМ по физблоку — мощный удар")));
        m.setEnchantmentGlintOverride(true);
        m.getPersistentDataContainer().set(KEY, PersistentDataType.BYTE, (byte) 1);
        it.setItemMeta(m);
        return it;
    }

    private static Component line(String s) {
        return Component.text(s, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false);
    }

    public static boolean is(ItemStack it) {
        if (it == null || it.getType() != Material.BLAZE_ROD || !it.hasItemMeta()) return false;
        return it.getItemMeta().getPersistentDataContainer().has(KEY, PersistentDataType.BYTE);
    }
}
