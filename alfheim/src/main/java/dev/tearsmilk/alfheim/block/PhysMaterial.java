package dev.tearsmilk.alfheim.block;

import org.bukkit.Material;
import org.bukkit.Tag;

/** Физические свойства блока: масса, трение, упругость. */
public record PhysMaterial(float mass, float friction, float restitution) {

    public static PhysMaterial of(Material m) {
        float hard = m.getHardness();
        float blast = m.getBlastResistance();
        float mass;
        if (hard < 0) mass = 60f;
        else mass = 1f + 0.6f * hard + 0.02f * Math.min(blast, 2000f);
        mass = clamp(mass, 0.3f, 60f);
        float friction = 0.6f;
        float rest = 0.1f;
        String n = m.name();
        if (m == Material.ICE || m == Material.PACKED_ICE || m == Material.FROSTED_ICE) friction = 0.03f;
        else if (m == Material.BLUE_ICE) friction = 0.01f;
        else if (m == Material.SLIME_BLOCK) { rest = 0.85f; friction = 0.8f; }
        else if (m == Material.HONEY_BLOCK) { rest = 0f; friction = 1.0f; mass *= 0.8f; }
        else if (Tag.WOOL.isTagged(m) || Tag.LEAVES.isTagged(m)) { rest = 0.02f; mass = 0.5f; friction = 0.9f; }
        else if (n.endsWith("_CONCRETE_POWDER") || m == Material.SAND || m == Material.RED_SAND || m == Material.GRAVEL) {
            friction = 0.85f; rest = 0.02f;
        } else if (n.contains("GLASS")) { rest = 0.25f; friction = 0.35f; }
        else if (m == Material.IRON_BLOCK || m == Material.GOLD_BLOCK || m == Material.NETHERITE_BLOCK
                || m == Material.ANVIL || m == Material.CHIPPED_ANVIL || m == Material.DAMAGED_ANVIL) {
            mass *= 1.8f; rest = 0.15f;
        }
        return new PhysMaterial(mass, friction, rest);
    }

    private static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }
}
