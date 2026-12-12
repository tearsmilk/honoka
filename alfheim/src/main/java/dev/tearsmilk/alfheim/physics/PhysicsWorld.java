package dev.tearsmilk.alfheim.physics;

import com.github.stephengold.joltjni.Body;
import com.github.stephengold.joltjni.BodyCreationSettings;
import com.github.stephengold.joltjni.BodyInterface;
import com.github.stephengold.joltjni.MassProperties;
import com.github.stephengold.joltjni.PhysicsSettings;
import com.github.stephengold.joltjni.PhysicsSystem;
import com.github.stephengold.joltjni.TwoBodyConstraint;
import com.github.stephengold.joltjni.TwoBodyConstraintRef;
import com.github.stephengold.joltjni.TwoBodyConstraintSettings;
import com.github.stephengold.joltjni.Vec3;
import com.github.stephengold.joltjni.readonly.ConstCollisionGroup;
import com.github.stephengold.joltjni.readonly.ConstShape;
import com.github.stephengold.joltjni.enumerate.EActivation;
import com.github.stephengold.joltjni.enumerate.EBodyType;
import com.github.stephengold.joltjni.enumerate.EMotionQuality;
import com.github.stephengold.joltjni.enumerate.EMotionType;
import com.github.stephengold.joltjni.enumerate.EOverrideMassProperties;
import dev.tearsmilk.alfheim.Settings;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.World;

/** Физический мир Jolt, привязанный к миру Bukkit. Шаг = 1 серверный тик. */
public final class PhysicsWorld {
    public static final float DT = 0.05f;
    private static final int OPTIMIZE_MIN_ADDS = 32;
    private static final long OPTIMIZE_INTERVAL_NANOS = 10_000_000_000L;

    final PhysicsRuntime rt;
    public final World world;
    final PhysicsSystem sys;
    public final BodyInterface bi;
    public final WorldCollision collision;
    public final PlayerColliders players;
    private final int maxBodies;
    private int staticAdds;
    private long lastOptimizeNanos = System.nanoTime();
    /** Замороженные тела: id → {vx,vy,vz,wx,wy,wz}. */
    private final Map<Integer, float[]> frozen = new HashMap<>();
    private final Vec3 tmpV = new Vec3();
    private final Vec3 tmpW = new Vec3();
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
        // Jolt обновляет broadphase инкрементально; полная перестройка дорогая и не для каждого кадра.
        // Делаем её редко: не чаще раза в 10 с и только после крупной пачки статических мешей.
        long now = System.nanoTime();
        if (staticAdds >= OPTIMIZE_MIN_ADDS && now - lastOptimizeNanos >= OPTIMIZE_INTERVAL_NANOS) {
            sys.optimizeBroadPhase();
            staticAdds = 0;
            lastOptimizeNanos = now;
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
        /** Слой объекта; -1 — по флагу pushable (PUSHABLE/MOVING). */
        public int layer = -1;
        /** Группа столкновений (например, части одного рэгдолла не сталкиваются между собой). */
        public ConstCollisionGroup group;
        /** Затухания; NaN — из конфига. */
        public float linearDamping = Float.NaN;
        public float angularDamping = Float.NaN;
    }

    public int createBody(BodySpec b, Settings cfg) {
        Body body = createBodyObject(b, cfg);
        return body == null ? -1 : body.getId();
    }

    /** Как {@link #createBody}, но возвращает само тело (нужно для связей). null — не удалось. */
    public Body createBodyObject(BodySpec b, Settings cfg) {
        if (!hasRoom()) return null;
        BodyCreationSettings s = new BodyCreationSettings();
        MassProperties mp = new MassProperties();
        try {
            mp.setMass(Math.max(0.05f, b.mass));
            s.setShape(b.shape)
                    .setMotionType(EMotionType.Dynamic)
                    .setObjectLayer(b.layer >= 0 ? b.layer : (b.pushable ? Layers.PUSHABLE : Layers.MOVING))
                    .setPosition(b.x, b.y, b.z)
                    .setRotation(b.qx, b.qy, b.qz, b.qw)
                    .setFriction(b.friction)
                    .setRestitution(b.restitution)
                    .setLinearDamping(Float.isNaN(b.linearDamping) ? cfg.linearDamping : b.linearDamping)
                    .setAngularDamping(Float.isNaN(b.angularDamping) ? cfg.angularDamping : b.angularDamping)
                    .setGravityFactor(b.gravityFactor)
                    .setMotionQuality(EMotionQuality.LinearCast)
                    // секции мира — отдельные меши: без этого тела цепляются за стыки секций
                    .setEnhancedInternalEdgeRemoval(true)
                    .setAllowSleeping(true)
                    .setLinearVelocity(b.vx, b.vy, b.vz)
                    .setAngularVelocity(b.wx, b.wy, b.wz)
                    .setMaxLinearVelocity(Math.max(5f, cfg.maxSpeed))
                    .setOverrideMassProperties(EOverrideMassProperties.CalculateInertia)
                    .setMassPropertiesOverride(mp);
            if (b.massFromShape) s.setOverrideMassProperties(EOverrideMassProperties.CalculateMassAndInertia);
            if (b.group != null) s.setCollisionGroup(b.group);
            Body body = bi.createBody(s);
            bi.addBody(body.getId(), b.active ? EActivation.Activate : EActivation.DontActivate);
            return body;
        } catch (Throwable t) {
            rt.warn("не удалось создать тело: " + t);
            return null;
        } finally {
            s.close();
            mp.close();
        }
    }

    public void removeBody(int id) {
        if (id < 0) return;
        frozen.remove(id);
        bi.removeBody(id);
        bi.destroyBody(id);
    }

    /**
     * Заморозить тело: запомнить линейную/угловую скорость и усыпить его.
     * Повторный вызов для уже замороженного тела ничего не делает. Снимается {@link #thaw}.
     */
    public void freeze(int id) {
        if (id < 0 || frozen.containsKey(id)) return;
        bi.getLinearAndAngularVelocity(id, tmpV, tmpW);
        frozen.put(id, new float[]{tmpV.getX(), tmpV.getY(), tmpV.getZ(), tmpW.getX(), tmpW.getY(), tmpW.getZ()});
        bi.setLinearAndAngularVelocity(id, 0f, 0f, 0f, 0f, 0f, 0f);
        bi.deactivateBody(id);
    }

    /** Разморозить тело, вернув скорости, сохранённые в {@link #freeze}. Для незамороженного — ничего. */
    public void thaw(int id) {
        float[] v = frozen.remove(id);
        if (v == null) return;
        bi.activateBody(id);
        bi.setLinearAndAngularVelocity(id, v[0], v[1], v[2], v[3], v[4], v[5]);
    }

    public boolean isFrozen(int id) { return frozen.containsKey(id); }

    /** Создать связь между телами и добавить её в мир. Держи ссылку до {@link #removeConstraint}. */
    public TwoBodyConstraintRef addConstraint(TwoBodyConstraintSettings settings, Body a, Body b) {
        try {
            TwoBodyConstraint c = settings.create(a, b);
            TwoBodyConstraintRef ref = c.toRef();
            sys.addConstraint(ref);
            return ref;
        } catch (Throwable t) {
            rt.warn("не удалось создать связь: " + t);
            return null;
        }
    }

    /** Убрать связь из мира (до удаления её тел). */
    public void removeConstraint(TwoBodyConstraintRef ref) {
        if (ref == null) return;
        try {
            sys.removeConstraint(ref.getPtr());
        } finally {
            ref.close();
        }
    }

    /** Сам PhysicsSystem — для модулей, которым нужно больше, чем даёт ядро. */
    public PhysicsSystem system() { return sys; }

    public PhysicsRuntime runtime() { return rt; }

    void destroy() {
        players.destroyAll();
        frozen.clear();
        collision.destroyAll();
        sys.forgetMe();
        sys.close();
    }

    public long lastStepNanos() { return lastStepNanos; }
    public int activeBodies() { return sys.getNumActiveBodies(EBodyType.RigidBody); }
    public int totalBodies() { return sys.getNumBodies(); }
}
