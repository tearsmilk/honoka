package dev.tearsmilk.alfheim;

import org.bukkit.configuration.file.FileConfiguration;

/** Снимок config.yml. */
public final class Settings {
    public float gravity;
    public int substeps;
    public int threads;
    public int maxBodies;
    public float linearDamping;
    public float angularDamping;
    public float maxSpeed;
    public int sectionBuilds;
    public int sectionVerify;
    public int sectionIdle;

    public int maxBlocks;
    public double parkDistance;
    public boolean playerPush;
    public double impactThreshold;

    public double holdDistance;
    public double holdMin;
    public double holdMax;
    public double holdForce;
    public double holdMaxSpeed;
    public double holdBreak;
    public double throwSpeed;
    public double punchSpeed;

    public boolean explosions;
    public int explosionMaxBlocks;
    public double explosionPower;
    public double explosionPushMul;

    public static Settings load(FileConfiguration c) {
        Settings s = new Settings();
        s.gravity = (float) c.getDouble("physics.gravity", 24.0);
        s.substeps = Math.max(1, c.getInt("physics.substeps", 2));
        s.threads = c.getInt("physics.threads", 0);
        s.maxBodies = Math.max(256, c.getInt("physics.max-bodies", 6000));
        s.linearDamping = (float) c.getDouble("physics.linear-damping", 0.05);
        s.angularDamping = (float) c.getDouble("physics.angular-damping", 0.08);
        s.maxSpeed = (float) c.getDouble("physics.max-speed", 60.0);
        s.sectionBuilds = Math.max(1, c.getInt("physics.section-builds-per-tick", 6));
        s.sectionVerify = Math.max(0, c.getInt("physics.section-verify-per-tick", 4));
        s.sectionIdle = Math.max(40, c.getInt("physics.section-idle-ticks", 600));

        s.maxBlocks = Math.max(1, c.getInt("blocks.max", 800));
        s.parkDistance = c.getDouble("blocks.park-distance", 96);
        s.playerPush = c.getBoolean("blocks.player-push", true);
        s.impactThreshold = c.getDouble("blocks.impact-threshold", 6.0);

        s.holdDistance = c.getDouble("hold.distance", 3.0);
        s.holdMin = c.getDouble("hold.min-distance", 1.5);
        s.holdMax = c.getDouble("hold.max-distance", 8.0);
        s.holdForce = c.getDouble("hold.force", 14.0);
        s.holdMaxSpeed = c.getDouble("hold.max-speed", 30.0);
        s.holdBreak = c.getDouble("hold.break-distance", 6.0);
        s.throwSpeed = c.getDouble("hold.throw-speed", 24.0);
        s.punchSpeed = c.getDouble("hold.punch-speed", 7.0);

        s.explosions = c.getBoolean("explosions.enabled", true);
        s.explosionMaxBlocks = Math.max(0, c.getInt("explosions.max-blocks", 80));
        s.explosionPower = c.getDouble("explosions.power", 1.0);
        s.explosionPushMul = c.getDouble("explosions.push-radius-mul", 2.0);
        return s;
    }
}
