package dev.tearsmilk.alfheim.structure;

import org.bukkit.configuration.file.FileConfiguration;

/** Снимок секции {@code structures:} из config.yml. */
final class StructureConfig {
    boolean enabled;
    int max;
    boolean treeFelling;
    int treeMaxBlocks;
    float treeTipSpeed;
    int treeRestTicks;
    int treeMaxLifeTicks;
    boolean treeShatterPhysblocks;
    int liftMaxBlocks;
    int liftMaxRadius;
    int maxHitboxes;
    double impactThreshold;
    boolean fracture;
    double fractureThreshold;
    int fractureMaxBlocks;

    static StructureConfig load(FileConfiguration c) {
        StructureConfig s = new StructureConfig();
        s.enabled = c.getBoolean("structures.enabled", true);
        s.max = Math.max(1, c.getInt("structures.max", 16));
        s.treeFelling = c.getBoolean("structures.tree-felling", true);
        s.treeMaxBlocks = Math.max(2, c.getInt("structures.tree-max-blocks", 400));
        s.treeTipSpeed = (float) c.getDouble("structures.tree-tip-speed", 0.9);
        s.treeRestTicks = Math.max(1, c.getInt("structures.tree-rest-ticks", 60));
        s.treeMaxLifeTicks = Math.max(40, c.getInt("structures.tree-max-life-ticks", 900));
        s.treeShatterPhysblocks = c.getBoolean("structures.tree-shatter-physblocks", false);
        s.liftMaxBlocks = Math.max(2, c.getInt("structures.lift-max-blocks", 1500));
        s.liftMaxRadius = Math.max(1, c.getInt("structures.lift-max-radius", 32));
        s.maxHitboxes = Math.max(1, c.getInt("structures.max-hitboxes", 256));
        s.impactThreshold = c.getDouble("structures.impact-threshold", 7.0);
        s.fracture = c.getBoolean("structures.fracture", true);
        s.fractureThreshold = c.getDouble("structures.fracture-threshold", 14.0);
        s.fractureMaxBlocks = Math.max(0, c.getInt("structures.fracture-max-blocks", 6));
        return s;
    }
}
