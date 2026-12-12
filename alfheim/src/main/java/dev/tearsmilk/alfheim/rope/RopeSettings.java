package dev.tearsmilk.alfheim.rope;

import org.bukkit.Material;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

/** Снимок секции {@code ropes:} из config.yml. */
final class RopeSettings {
    int max;
    double maxLength;
    double slack;
    int substeps;
    int iterations;
    double damping;
    boolean collision;
    double radius;
    double friction;
    double stiffness;
    double maxCorrection;
    double tautSlop;
    double breakStretch;
    double swingPump;
    double reelStep;
    double reach;
    /** Картинка: максимум BlockDisplay на одну верёвку и на все верёвки сервера. */
    int renderSegments;
    int maxDisplays;
    Kind rope;
    Kind chain;

    /** Вид верёвки: шаг сегмента, толщина картинки, блок. */
    static final class Kind {
        double segment;
        float thickness;
        BlockData block;
    }

    static RopeSettings load(FileConfiguration root) {
        ConfigurationSection c = root.getConfigurationSection("ropes");
        if (c == null) c = new YamlConfiguration();
        RopeSettings s = new RopeSettings();
        s.max = Math.max(1, c.getInt("max", 64));
        s.maxLength = Math.max(2, c.getDouble("max-length", 48.0));
        s.slack = Math.max(1.0, c.getDouble("slack", 1.03));
        s.substeps = Math.max(1, Math.min(16, c.getInt("substeps", 4)));
        s.iterations = Math.max(1, Math.min(64, c.getInt("iterations", 16)));
        s.damping = Math.max(0.5, Math.min(1.0, c.getDouble("damping", 0.985)));
        s.collision = c.getBoolean("collision", true);
        s.radius = Math.max(0.0, c.getDouble("collision-radius", 0.08));
        s.friction = Math.max(0.0, Math.min(1.0, c.getDouble("friction", 0.5)));
        s.stiffness = Math.max(0.0, Math.min(1.0, c.getDouble("stiffness", 0.35)));
        s.maxCorrection = Math.max(0.5, c.getDouble("max-correction", 10.0));
        s.tautSlop = Math.max(0.0, c.getDouble("taut-slop", 0.04));
        s.breakStretch = Math.max(1.0, c.getDouble("break-stretch", 8.0));
        s.swingPump = Math.max(0.0, c.getDouble("swing-pump", 0.02));
        s.reelStep = Math.max(0.05, c.getDouble("reel-step", 0.5));
        s.reach = Math.max(2.0, c.getDouble("reach", 6.0));
        s.renderSegments = Math.max(2, Math.min(160, c.getInt("render-segments", 24)));
        s.maxDisplays = Math.max(s.renderSegments, c.getInt("max-displays", 1536));
        s.rope = kind(c, "rope", 0.5, 0.08, Material.BROWN_WOOL);
        s.chain = kind(c, "chain", 0.6, 1.0, Material.IRON_CHAIN);
        return s;
    }

    private static Kind kind(ConfigurationSection c, String p, double seg, double th, Material def) {
        Kind k = new Kind();
        k.segment = Math.max(0.15, Math.min(2.0, c.getDouble(p + "-segment", seg)));
        k.thickness = (float) Math.max(0.01, Math.min(2.0, c.getDouble(p + "-thickness", th)));
        Material m = Material.matchMaterial(c.getString(p + "-block", def.name()));
        if (m == null || !m.isBlock() || m.isAir()) m = def;
        k.block = m.createBlockData();
        return k;
    }
}
