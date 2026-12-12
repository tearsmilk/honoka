package dev.tearsmilk.alfheim.physics;

import com.github.stephengold.joltjni.Body;
import com.github.stephengold.joltjni.BodyCreationSettings;
import com.github.stephengold.joltjni.BodyInterface;
import com.github.stephengold.joltjni.MassProperties;
import com.github.stephengold.joltjni.PhysicsSettings;
import com.github.stephengold.joltjni.PhysicsSystem;
import com.github.stephengold.joltjni.readonly.ConstShape;
import com.github.stephengold.joltjni.enumerate.EActivation;
import com.github.stephengold.joltjni.enumerate.EBodyType;
import com.github.stephengold.joltjni.enumerate.EMotionQuality;
import com.github.stephengold.joltjni.enumerate.EMotionType;
import com.github.stephengold.joltjni.enumerate.EOverrideMassProperties;
import dev.tearsmilk.alfheim.Settings;
import org.bukkit.World;

/** Физический мир Jolt, привязанный к миру Bukkit. Шаг = 1 серверный тик. */
public final class PhysicsWorld {
    public static final float DT = 0.05f;

    final PhysicsRuntime rt;
    public final World world;
    final PhysicsSystem sys;
    public final BodyInterface bi;
    public final WorldCollision collision;
    public final PlayerColliders players;
    private final int maxBodies;
    private int staticAdds;
    private long lastStepNanos;
    private int lastError;

    PhysicsWorld(PhysicsRuntime rt, World world, Settings cfg) {
        this.rt = rt;
        this.world = world;
        this.maxBodies = cfg.maxBodies;
        this.sys = rt.layers().newSystem(maxBodies, 65536, 20480);
        this.bi = sys.getBodyInterface();
        this.collision = new WorldCollision(this, new BlockSampler(world, rt.shapeCache()));
        this.players = new PlayerColliders(this);
        PhysicsSettings ps = sys.getPhysicsSettings();
        ps.setPenetrationSlop(0.005f);
        sys.setPhysicsSettings(ps);
        applyGravity(cfg);
    }

    public void applyGravity(Settings cfg) {
        sys.setGravity(0f, -cfg.gravity, 0f);
    }

    public void beginTick() { collision.beginTick(); }

    public void step(Settings cfg) {
        if (staticAdds >= 8) {
            sys.optimizeBroadPhase();
            staticAdds = 0;
        }
        long t0 = System.nanoTime();
        int err = sys.update(DT, Math.max(1, cfg.substeps), rt.temp(), rt.jobs());
        lastStepNanos = System.nanoTime() - t0;
        if (err != 0 && err != lastError) {
            rt.warn("Jolt update error=" + err + " в мире " + world.getName()
                    + " (переполнены пары/контакты — уменьши число тел)");
        }
        lastError = err;
    }

    public boolean hasRoom() { return sys.getNumBodies() < maxBodies - 4; }

    void noteStaticAdded() { staticAdds++; }

    /** Параметры нового динамического тела. Скорости — в блоках/с. */
    public static final class BodySpec {
        public ConstShape shape;
        public double x, y, z;
        public float qx, qy, qz, qw = 1f;
        public float vx, vy, vz, wx, wy, wz;
        public float mass = 1f;
        public float friction = 0.6f;
        public float restitution = 0.05f;
        public float gravityFactor = 1f;
        public boolean pushable = true;
        public boolean active = true;
        /** true — масса, центр масс и инерция считаются по форме (плотности под-форм), mass игнорируется. */
        public boolean massFromShape;
    }

    public int createBody(BodySpec b, Settings cfg) {
        if (!hasRoom()) return -1;
        BodyCreationSettings s = new BodyCreationSettings();
        MassProperties mp = new MassProperties();
        try {
            mp.setMass(Math.max(0.05f, b.mass));
            s.setShape(b.shape)
                    .setMotionType(EMotionType.Dynamic)
                    .setObjectLayer(b.pushable ? Layers.PUSHABLE : Layers.MOVING)
                    .setPosition(b.x, b.y, b.z)
                    .setRotation(b.qx, b.qy, b.qz, b.qw)
                    .setFriction(b.friction)
                    .setRestitution(b.restitution)
                    .setLinearDamping(cfg.linearDamping)
                    .setAngularDamping(cfg.angularDamping)
                    .setGravityFactor(b.gravityFactor)
                    .setMotionQuality(EMotionQuality.LinearCast)
                    .setAllowSleeping(true)
                    .setLinearVelocity(b.vx, b.vy, b.vz)
                    .setAngularVelocity(b.wx, b.wy, b.wz)
                    .setMaxLinearVelocity(Math.max(5f, cfg.maxSpeed))
                    .setOverrideMassProperties(EOverrideMassProperties.CalculateInertia)
                    .setMassPropertiesOverride(mp);
            if (b.massFromShape) s.setOverrideMassProperties(EOverrideMassProperties.CalculateMassAndInertia);
            Body body = bi.createBody(s);
            int id = body.getId();
            bi.addBody(id, b.active ? EActivation.Activate : EActivation.DontActivate);
            return id;
        } catch (Throwable t) {
            rt.warn("не удалось создать тело: " + t);
            return -1;
        } finally {
            s.close();
            mp.close();
        }
    }

    public void removeBody(int id) {
        if (id < 0) return;
        bi.removeBody(id);
        bi.destroyBody(id);
    }

    void destroy() {
        players.destroyAll();
        collision.destroyAll();
        sys.forgetMe();
        sys.close();
    }

    public long lastStepNanos() { return lastStepNanos; }
    public int activeBodies() { return sys.getNumActiveBodies(EBodyType.RigidBody); }
    public int totalBodies() { return sys.getNumBodies(); }
}
