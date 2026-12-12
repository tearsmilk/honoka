package dev.tearsmilk.alfheim.ragdoll;

import org.bukkit.configuration.file.FileConfiguration;

/** Секция ragdolls в config.yml. */
public final class RagdollSettings {
    public boolean onDeath;
    public boolean players;
    public boolean mobs;
    public int lifetimeTicks;
    public int commandLifetimeTicks;
    public int max;
    public double launchSpeed;
    public double explosionLaunch;
    public boolean skinColors;
    public boolean hideMobBody;

    public static RagdollSettings load(FileConfiguration c) {
        RagdollSettings s = new RagdollSettings();
        s.onDeath = c.getBoolean("ragdolls.on-death", true);
        s.players = c.getBoolean("ragdolls.players", true);
        s.mobs = c.getBoolean("ragdolls.mobs", true);
        s.lifetimeTicks = Math.max(20, c.getInt("ragdolls.lifetime-ticks", 400));
        s.commandLifetimeTicks = Math.max(20, c.getInt("ragdolls.command-lifetime-ticks", 1200));
        s.max = Math.max(1, c.getInt("ragdolls.max", 30));
        s.launchSpeed = c.getDouble("ragdolls.launch-speed", 7.0);
        s.explosionLaunch = c.getDouble("ragdolls.explosion-launch", 14.0);
        s.skinColors = c.getBoolean("ragdolls.skin-colors", true);
        s.hideMobBody = c.getBoolean("ragdolls.hide-mob-body", true);
        return s;
    }
}
