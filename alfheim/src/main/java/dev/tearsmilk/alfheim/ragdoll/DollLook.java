package dev.tearsmilk.alfheim.ragdoll;

import com.destroystokyo.paper.profile.PlayerProfile;
import java.util.EnumMap;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

/**
 * Внешний вид куклы без ресурспака: голова (предмет-голова или блок) и блоки для шести «слотов» тела.
 * Слоты повторяют раскладку скина: верх/низ торса, рукав/кисть, штанина/обувь.
 */
public final class DollLook {
    public static final int SHIRT = 0, WAIST = 1, SLEEVE = 2, HAND = 3, PANTS = 4, SHOES = 5, SLOTS = 6;

    /** Предмет головы (PLAYER_HEAD с профилем, ZOMBIE_HEAD…) или null — тогда голова-блок {@link #headBlock}. */
    final ItemStack headItem;
    final Material headBlock;
    final Material[] slots;
    /** Тонкие конечности (скелеты). */
    final boolean thin;

    DollLook(ItemStack headItem, Material headBlock, Material[] slots, boolean thin) {
        this.headItem = headItem;
        this.headBlock = headBlock == null ? Material.WHITE_TERRACOTTA : headBlock;
        this.slots = slots;
        this.thin = thin;
    }

    DollLook withSlots(Material[] s) { return new DollLook(headItem, headBlock, s.clone(), thin); }

    /** Цвета Стива — пока скин игрока не скачан. */
    static final Material[] STEVE = {
            Material.CYAN_CONCRETE, Material.CYAN_CONCRETE, Material.CYAN_CONCRETE,
            Material.WHITE_TERRACOTTA, Material.BLUE_CONCRETE, Material.GRAY_CONCRETE};

    static DollLook player(PlayerProfile profile, Material[] colors) {
        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        if (profile != null && head.getItemMeta() instanceof SkullMeta sm) {
            sm.setPlayerProfile(profile);
            head.setItemMeta(sm);
        }
        return new DollLook(head, null, (colors != null ? colors : STEVE).clone(), false);
    }

    // ------------------------------------------------------------------ мобы

    private static final Map<EntityType, DollLook> MOBS = new EnumMap<>(EntityType.class);

    private static void mob(EntityType t, Material headItem, Material headBlock, boolean thin,
                            Material shirt, Material waist, Material sleeve, Material hand, Material pants, Material shoes) {
        MOBS.put(t, new DollLook(headItem == null ? null : new ItemStack(headItem), headBlock,
                new Material[]{shirt, waist, sleeve, hand, pants, shoes}, thin));
    }

    static {
        Material cyan = Material.CYAN_CONCRETE, zskin = Material.LIME_TERRACOTTA;
        mob(EntityType.ZOMBIE, Material.ZOMBIE_HEAD, null, false,
                cyan, cyan, zskin, zskin, Material.BLUE_CONCRETE, Material.GRAY_CONCRETE);
        mob(EntityType.HUSK, null, Material.YELLOW_TERRACOTTA, false,
                Material.BROWN_TERRACOTTA, Material.BROWN_TERRACOTTA, Material.YELLOW_TERRACOTTA,
                Material.YELLOW_TERRACOTTA, Material.GRAY_TERRACOTTA, Material.BROWN_TERRACOTTA);
        mob(EntityType.DROWNED, null, Material.PRISMARINE, false,
                Material.LIGHT_BLUE_TERRACOTTA, Material.CYAN_TERRACOTTA, Material.PRISMARINE,
                Material.PRISMARINE, Material.CYAN_TERRACOTTA, Material.PRISMARINE);
        mob(EntityType.ZOMBIE_VILLAGER, null, Material.GREEN_TERRACOTTA, false,
                Material.BROWN_TERRACOTTA, Material.BROWN_TERRACOTTA, Material.BROWN_TERRACOTTA,
                zskin, Material.BROWN_TERRACOTTA, Material.GRAY_TERRACOTTA);
        mob(EntityType.VILLAGER, null, Material.WHITE_TERRACOTTA, false,
                Material.BROWN_CONCRETE, Material.BROWN_CONCRETE, Material.BROWN_CONCRETE,
                Material.WHITE_TERRACOTTA, Material.BROWN_CONCRETE, Material.GRAY_TERRACOTTA);
        mob(EntityType.WANDERING_TRADER, null, Material.WHITE_TERRACOTTA, false,
                Material.BLUE_TERRACOTTA, Material.BLUE_TERRACOTTA, Material.BLUE_TERRACOTTA,
                Material.WHITE_TERRACOTTA, Material.BLUE_TERRACOTTA, Material.BROWN_TERRACOTTA);
        Material illager = Material.LIGHT_GRAY_CONCRETE;
        mob(EntityType.PILLAGER, null, illager, false,
                Material.GRAY_CONCRETE, Material.BROWN_TERRACOTTA, Material.GRAY_CONCRETE,
                illager, Material.GRAY_TERRACOTTA, Material.BLACK_TERRACOTTA);
        mob(EntityType.VINDICATOR, null, illager, false,
                Material.GRAY_CONCRETE, Material.BLACK_CONCRETE, Material.GRAY_CONCRETE,
                illager, Material.BLACK_CONCRETE, Material.BLACK_CONCRETE);
        mob(EntityType.EVOKER, null, illager, false,
                Material.BLACK_CONCRETE, Material.YELLOW_CONCRETE, Material.BLACK_CONCRETE,
                illager, Material.BLACK_CONCRETE, Material.BLACK_CONCRETE);
        mob(EntityType.ILLUSIONER, null, illager, false,
                Material.BLUE_CONCRETE, Material.BLUE_CONCRETE, Material.BLUE_CONCRETE,
                illager, Material.BLUE_CONCRETE, Material.BLACK_CONCRETE);
        mob(EntityType.WITCH, null, Material.WHITE_TERRACOTTA, false,
                Material.PURPLE_TERRACOTTA, Material.GREEN_TERRACOTTA, Material.PURPLE_TERRACOTTA,
                Material.WHITE_TERRACOTTA, Material.PURPLE_TERRACOTTA, Material.BLACK_TERRACOTTA);
        Material bone = Material.BONE_BLOCK;
        mob(EntityType.SKELETON, Material.SKELETON_SKULL, null, true, bone, bone, bone, bone, bone, bone);
        mob(EntityType.STRAY, Material.SKELETON_SKULL, null, true,
                Material.CYAN_TERRACOTTA, Material.CYAN_TERRACOTTA, bone, bone, Material.CYAN_TERRACOTTA, bone);
        mob(EntityType.BOGGED, Material.SKELETON_SKULL, null, true,
                Material.MOSS_BLOCK, bone, bone, bone, Material.MOSS_BLOCK, bone);
        Material wither = Material.POLISHED_BLACKSTONE;
        mob(EntityType.WITHER_SKELETON, Material.WITHER_SKELETON_SKULL, null, true,
                wither, wither, wither, wither, wither, wither);
        Material moss = Material.MOSS_BLOCK;
        mob(EntityType.CREEPER, Material.CREEPER_HEAD, null, false, moss, moss, moss, moss, moss, moss);
        Material pink = Material.PINK_TERRACOTTA;
        mob(EntityType.PIGLIN, Material.PIGLIN_HEAD, null, false,
                pink, Material.BROWN_TERRACOTTA, pink, pink, Material.BROWN_TERRACOTTA, Material.BROWN_CONCRETE);
        mob(EntityType.PIGLIN_BRUTE, Material.PIGLIN_HEAD, null, false,
                Material.BLACK_TERRACOTTA, Material.GOLD_BLOCK, pink, pink, Material.BLACK_TERRACOTTA, Material.BROWN_CONCRETE);
        mob(EntityType.ZOMBIFIED_PIGLIN, Material.PIGLIN_HEAD, null, false,
                pink, Material.BROWN_TERRACOTTA, zskin, pink, Material.BROWN_TERRACOTTA, bone);
    }

    /** Вид для моба или null, если тип не гуманоид (такие мобы рэгдоллом не становятся). */
    static DollLook mob(EntityType t) {
        DollLook l = MOBS.get(t);
        return l == null ? null : new DollLook(l.headItem == null ? null : l.headItem.clone(), l.headBlock, l.slots.clone(), l.thin);
    }

    static boolean supports(EntityType t) { return MOBS.containsKey(t); }
}
