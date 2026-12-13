package dev.tearsmilk.alfheim.ragdoll;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.github.stephengold.joltjni.BoxShape;
import com.github.stephengold.joltjni.GroupFilterTable;
import com.github.stephengold.joltjni.GroupFilterTableRef;
import com.github.stephengold.joltjni.Vec3;
import dev.tearsmilk.alfheim.Settings;
import dev.tearsmilk.alfheim.block.BlockManager;
import dev.tearsmilk.alfheim.physics.PhysicsModule;
import dev.tearsmilk.alfheim.physics.PhysicsRuntime;
import dev.tearsmilk.alfheim.physics.PhysicsWorld;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Рэгдоллы: создание (смерть, команда), тик до/после шага Jolt, захват/бросок/удар, рендер без ресурспака. */
public final class RagdollManager implements PhysicsModule {
    public static final String TAG = "alfheim_ragdoll";
    private static final double REACH = 6.0;

    private final JavaPlugin plugin;
    private final PhysicsRuntime rt;
    private final BlockManager blocks;
    private final SkinColors skins;
    private RagdollSettings cfg;

    private final List<Doll> dolls = new ArrayList<>();
    private final Map<UUID, Hit> byEntity = new HashMap<>();
    private final Map<UUID, Grab> grabs = new HashMap<>();
    private BoxShape[] shapes;
    private GroupFilterTable filterTable;
    private GroupFilterTableRef filter;
    private int nextGroup = 1;
    private long tick;

    /** Часть куклы, по которой кликнули. */
    public record Hit(Doll doll, int part) {}

    private static final class Grab {
        Doll doll;
        int part;
        double distance;
        long since;
    }

    /** Один видимый кусок: Display на части тела. slot — слот DollLook (−1 у головы). */
    private record Piece(int part, int slot, Display entity, Vector3f off, Vector3f size, boolean item) {}

    public static final class Doll {
        final Ragdoll rd;
        final World world;
        DollLook look;
        final String skinKey;
        final List<Piece> pieces = new ArrayList<>();
        final Interaction[] hitboxes = new Interaction[Ragdoll.N];
        final float[][] hbSize = new float[Ragdoll.N][2];
        final double[][] sentPos = new double[Ragdoll.N][3];
        final Quaternionf[] sentRot = new Quaternionf[Ragdoll.N];
        int life;
        boolean skinned;
        boolean dead;
        boolean waiting;
        long lastHit;
        long lastImpact;
        long born;
        float pvx, pvy, pvz;
        /** pv устарела (кукла спала/была заморожена) — на следующем шаге только запомнить скорость. */
        boolean pvStale;

        Doll(Ragdoll rd, World world, DollLook look, String skinKey) {
            this.rd = rd;
            this.world = world;
            this.look = look;
            this.skinKey = skinKey;
            for (int i = 0; i < Ragdoll.N; i++) {
                sentRot[i] = new Quaternionf(0, 0, 0, 0);
                sentPos[i][0] = Double.NaN;
            }
        }

        double x() { return rd.pos[Ragdoll.TORSO][0]; }
        double y() { return rd.pos[Ragdoll.TORSO][1]; }
        double z() { return rd.pos[Ragdoll.TORSO][2]; }
    }

    public RagdollManager(JavaPlugin plugin, PhysicsRuntime rt, BlockManager blocks, FileConfiguration config) {
        this.plugin = plugin;
        this.rt = rt;
        this.blocks = blocks;
        this.skins = new SkinColors(plugin);
        this.cfg = RagdollSettings.load(config);
        // держит куклу — «занят» для других модулей (физблоки, структуры, верёвки)
        blocks.addHoldCheck(this::isHolding);
    }

    public void reload(FileConfiguration config) { this.cfg = RagdollSettings.load(config); }

    public RagdollSettings settings() { return cfg; }

    public int count() { return dolls.size(); }

    private Settings phys() { return rt.cfg(); }

    private boolean ensureShared() {
        if (!rt.ready()) return false;
        if (shapes == null) {
            shapes = new BoxShape[Ragdoll.N];
            for (int i = 0; i < Ragdoll.N; i++) {
                float[] h = Ragdoll.HALF[i];
                shapes[i] = new BoxShape(h[0], h[1], h[2], 0.03f);
            }
            filterTable = new GroupFilterTable(Ragdoll.N);
            for (int a = 0; a < Ragdoll.N; a++) {
                for (int b = a + 1; b < Ragdoll.N; b++) filterTable.disableCollision(a, b);
            }
            filter = filterTable.toRef();
        }
        return true;
    }

    // ------------------------------------------------------------------ создание

    /**
     * Создать куклу стоя, ступни в (x,y,z), лицом по yaw. vel/spin — блоки/с и рад/с (может быть null).
     * null — физика не готова или нет места.
     */
    public Doll spawn(World w, double x, double y, double z, float yaw, DollLook look, String skinKey,
                      Vector vel, Vector spin, int life) {
        if (!ensureShared() || look == null || w == null) return null;
        // мир мог выгрузиться (асинхронный путь команды): rt.world() создал бы для него новый физ-мир
        if (Bukkit.getWorld(w.getUID()) != w) return null;
        while (dolls.size() >= cfg.max) despawn(dolls.get(0), true);
        PhysicsWorld pw = rt.world(w);
        if (pw == null) return null;
        Quaternionf q = Ragdoll.facing(yaw);
        Vector3f v = vel == null ? new Vector3f() : new Vector3f((float) vel.getX(), (float) vel.getY(), (float) vel.getZ());
        float lim = Math.max(5f, phys().maxSpeed * 0.8f);
        if (v.length() > lim) v.normalize(lim);
        Vector3f s = spin == null ? new Vector3f() : new Vector3f((float) spin.getX(), (float) spin.getY(), (float) spin.getZ());
        int group = nextGroup++;
        if (nextGroup >= 0x3fffffff) nextGroup = 1;
        Ragdoll rd = Ragdoll.create(pw, phys(), shapes, filter, group, x, y, z, q, v, s);
        if (rd == null) return null;
        Doll d = new Doll(rd, w, look, skinKey);
        d.life = life;
        d.born = tick;
        d.pvx = v.x; d.pvy = v.y; d.pvz = v.z;
        dolls.add(d);
        boolean built;
        try {
            built = buildPieces(d);
        } catch (Throwable t) {
            plugin.getLogger().warning("[ragdoll] не удалось создать куклу: " + t);
            built = false;
        }
        // спавн сущностей отменён (защита региона и т.п.) — убрать всё созданное, моба не трогать
        if (!built) { despawn(d, false); return null; }
        render(d, true);
        if (d.dead) return null;
        if (skinKey != null && !d.skinned) {
            Material[] c = skins.cached(skinKey);
            if (c != null) reskin(d, c);
        }
        return d;
    }

    /** Кукла игрока (по профилю): голова — PLAYER_HEAD с профилем, тело — блоки под цвета скина. */
    public Doll spawnPlayer(PlayerProfile profile, Location feet, float yaw, Vector vel, Vector spin, int life) {
        String key = cfg.skinColors ? SkinColors.key(profile) : null;
        Material[] colors = skins.cached(key);
        Doll d = spawn(feet.getWorld(), feet.getX(), feet.getY(), feet.getZ(), yaw,
                DollLook.player(profile, colors), key, vel, spin, life);
        if (d != null && colors != null) d.skinned = true;
        if (d != null && key != null && colors == null) skins.fetch(profile, this::onSkinReady);
        return d;
    }

    /** Заранее скачать цвета скина (вход игрока), чтобы кукла при смерти сразу была в цвет. */
    public void prefetch(PlayerProfile profile) {
        if (cfg.skinColors) skins.fetch(profile, null);
    }

    public static boolean supportsMob(LivingEntity e) {
        return e instanceof Player || DollLook.supports(e.getType());
    }

    /** Кукла по смерти существа; скорость — от убившего удара. */
    public Doll spawnFromDeath(LivingEntity e, DamageSource src) {
        Location feet = e.getLocation();
        float yaw = e.getBodyYaw();
        Vector vel = launchVelocity(e, src);
        ThreadLocalRandom r = ThreadLocalRandom.current();
        Vector h = new Vector(vel.getX(), 0, vel.getZ());
        // кувырок вокруг оси, поперечной направлению полёта
        Vector spin = new Vector(h.getZ(), 0, -h.getX()).multiply(0.35)
                .add(new Vector(r.nextGaussian(), r.nextGaussian(), r.nextGaussian()).multiply(0.6));
        if (e instanceof Player p) {
            return spawnPlayer(p.getPlayerProfile(), feet, yaw, vel, spin, cfg.lifetimeTicks);
        }
        DollLook look = DollLook.mob(e.getType());
        if (look == null) return null;
        return spawn(feet.getWorld(), feet.getX(), feet.getY(), feet.getZ(), yaw, look, null, vel, spin, cfg.lifetimeTicks);
    }

    private Vector launchVelocity(LivingEntity e, DamageSource src) {
        Vector base = e.getVelocity().multiply(20.0 * 0.5);
        if (base.getY() < 0) base.setY(0);
        if (src == null) return base;
        DamageType type = src.getDamageType();
        boolean explosion = DamageType.EXPLOSION.equals(type) || DamageType.PLAYER_EXPLOSION.equals(type);
        Vector center = e.getLocation().toVector().add(new Vector(0, 1, 0));
        Vector dir = null;
        double dist = 0;
        Entity direct = src.getDirectEntity();
        if (direct instanceof Projectile && direct.getVelocity().lengthSquared() > 1e-6) {
            dir = direct.getVelocity().normalize();
        } else {
            Location at = src.getSourceLocation();
            if (at == null && src.getCausingEntity() != null) at = src.getCausingEntity().getLocation();
            if (at != null && at.getWorld() == e.getWorld()) {
                Vector d = center.clone().subtract(at.toVector());
                dist = d.length();
                if (!explosion) d.setY(0);
                if (d.lengthSquared() > 1e-6) dir = d.normalize();
            }
        }
        if (dir == null) return base;
        double speed = explosion ? cfg.explosionLaunch * Math.max(0.4, Math.min(1.2, 1.4 - dist / 6.0)) : cfg.launchSpeed;
        return base.add(dir.multiply(speed)).add(new Vector(0, speed * (explosion ? 0.45 : 0.35), 0));
    }

    private void onSkinReady(String key) {
        Material[] c = skins.cached(key);
        if (c == null) return;
        for (Doll d : dolls) {
            if (!d.dead && !d.skinned && key.equals(d.skinKey)) reskin(d, c);
        }
    }

    private void reskin(Doll d, Material[] colors) {
        d.look = d.look.withSlots(colors);
        d.skinned = true;
        for (Piece pc : d.pieces) {
            if (pc.slot >= 0 && pc.entity instanceof BlockDisplay bd && bd.isValid()) {
                bd.setBlock(colors[pc.slot].createBlockData());
            }
        }
    }

    // ------------------------------------------------------------------ сущности

    /** false — какую-то сущность не дали заспавнить (отменённый EntitySpawnEvent). */
    private boolean buildPieces(Doll d) {
        DollLook l = d.look;
        if (l.headItem != null) {
            addItem(d, Ragdoll.HEAD, l.headItem);
        } else {
            addBlock(d, Ragdoll.HEAD, -1, l.headBlock, new Vector3f(), new Vector3f(0.5f, 0.5f, 0.5f));
        }
        addBlock(d, Ragdoll.TORSO, DollLook.SHIRT, l.slots[DollLook.SHIRT], new Vector3f(0, 0.125f, 0), new Vector3f(0.5f, 0.5f, 0.25f));
        addBlock(d, Ragdoll.TORSO, DollLook.WAIST, l.slots[DollLook.WAIST], new Vector3f(0, -0.25f, 0), new Vector3f(0.5f, 0.25f, 0.25f));
        float w = l.thin ? 0.125f : 0.25f;
        for (int arm : new int[]{Ragdoll.ARM_R, Ragdoll.ARM_L}) {
            addBlock(d, arm, DollLook.SLEEVE, l.slots[DollLook.SLEEVE], new Vector3f(0, 0.125f, 0), new Vector3f(w, 0.5f, w));
            addBlock(d, arm, DollLook.HAND, l.slots[DollLook.HAND], new Vector3f(0, -0.25f, 0), new Vector3f(w, 0.25f, w));
        }
        for (int leg : new int[]{Ragdoll.LEG_R, Ragdoll.LEG_L}) {
            addBlock(d, leg, DollLook.PANTS, l.slots[DollLook.PANTS], new Vector3f(0, 0.09375f, 0), new Vector3f(w, 0.5625f, w));
            addBlock(d, leg, DollLook.SHOES, l.slots[DollLook.SHOES], new Vector3f(0, -0.28125f, 0), new Vector3f(w, 0.1875f, w));
        }
        for (int i = 0; i < Ragdoll.N; i++) {
            final int part = i;
            Location at = partLoc(d, i);
            Interaction hb = d.world.spawn(at, Interaction.class, it -> {
                it.setInteractionWidth(0.5f);
                it.setInteractionHeight(0.5f);
                it.setResponsive(true);
                prep(it);
            });
            d.hitboxes[i] = hb;
            if (!hb.isValid()) return false;
            byEntity.put(hb.getUniqueId(), new Hit(d, part));
        }
        for (Piece pc : d.pieces) if (!pc.entity.isValid()) return false;
        return true;
    }

    private static void prep(Entity e) {
        e.setPersistent(false);
        e.addScoreboardTag(TAG);
        e.addScoreboardTag(BlockManager.TAG);
    }

    private static void prepDisplay(Display x) {
        prep(x);
        x.setTeleportDuration(1);
        x.setInterpolationDelay(0);
        x.setInterpolationDuration(1);
        x.setShadowRadius(0f);
    }

    private Location partLoc(Doll d, int part) {
        double[] c = d.rd.pos[part];
        return new Location(d.world, c[0], c[1], c[2]);
    }

    private void addBlock(Doll d, int part, int slot, Material m, Vector3f off, Vector3f size) {
        BlockDisplay e = d.world.spawn(partLoc(d, part), BlockDisplay.class, x -> {
            x.setBlock(m.createBlockData());
            prepDisplay(x);
        });
        d.pieces.add(new Piece(part, slot, e, off, size, false));
    }

    private void addItem(Doll d, int part, org.bukkit.inventory.ItemStack item) {
        ItemDisplay e = d.world.spawn(partLoc(d, part), ItemDisplay.class, x -> {
            x.setItemStack(item);
            x.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            prepDisplay(x);
        });
        d.pieces.add(new Piece(part, -1, e, new Vector3f(), new Vector3f(1f, 1f, 1f), true));
    }

    private static Transformation transform(Piece pc, Quaternionf q) {
        if (pc.item) {
            // голова-предмет масштаба 1 — куб 0.5 с центром на 0.25 ниже точки привязки
            Vector3f tr = q.transform(new Vector3f(pc.off).add(0f, 0.25f * pc.size.y, 0f), new Vector3f());
            return new Transformation(tr, new Quaternionf(q), new Vector3f(pc.size), new Quaternionf());
        }
        Vector3f corner = new Vector3f(pc.off).sub(pc.size.x / 2f, pc.size.y / 2f, pc.size.z / 2f);
        return new Transformation(q.transform(corner, new Vector3f()), new Quaternionf(q),
                new Vector3f(pc.size).mul(1.002f), new Quaternionf());
    }

    // ------------------------------------------------------------------ удаление

    private void despawn(Doll d, boolean poof) {
        if (d.dead) return;
        d.dead = true;
        dolls.remove(d);
        grabs.values().removeIf(g -> g.doll == d);
        if (poof) {
            for (int i = 0; i < Ragdoll.N; i++) {
                double[] c = d.rd.pos[i];
                d.world.spawnParticle(Particle.POOF, c[0], c[1], c[2], 3, 0.12, 0.12, 0.12, 0.02);
            }
            d.world.playSound(new Location(d.world, d.x(), d.y(), d.z()), Sound.ENTITY_GENERIC_EXTINGUISH_FIRE,
                    SoundCategory.NEUTRAL, 0.35f, 1.6f);
        }
        for (Piece pc : d.pieces) if (pc.entity != null) pc.entity.remove();
        for (Interaction hb : d.hitboxes) {
            if (hb == null) continue;
            byEntity.remove(hb.getUniqueId());
            hb.remove();
        }
        d.rd.destroy();
    }

    public int clear() {
        int n = dolls.size();
        for (Doll d : new ArrayList<>(dolls)) despawn(d, false);
        return n;
    }

    public void removeWorld(World w) {
        for (Doll d : new ArrayList<>(dolls)) if (d.world.equals(w)) despawn(d, false);
    }

    /** Части — отдельные непостоянные сущности: выгрузка чанка любой из них ломает куклу. */
    public void removeChunk(World w, int cx, int cz) {
        for (Doll d : new ArrayList<>(dolls)) {
            if (!d.world.equals(w)) continue;
            for (int i = 0; i < Ragdoll.N; i++) {
                double[] c = d.rd.pos[i];
                if (((int) Math.floor(c[0]) >> 4) == cx && ((int) Math.floor(c[2]) >> 4) == cz) {
                    despawn(d, false);
                    break;
                }
            }
        }
    }

    public void removePlayer(UUID id) { grabs.remove(id); }

    @Override
    public void shutdown() {
        clear();
        grabs.clear();
        skins.shutdown();
    }

    // ------------------------------------------------------------------ захват / удары

    public Hit hit(Entity e) { return e == null ? null : byEntity.get(e.getUniqueId()); }

    public boolean isHolding(Player p) { return grabs.containsKey(p.getUniqueId()); }

    public boolean justGrabbed(Player p) {
        Grab g = grabs.get(p.getUniqueId());
        return g != null && tick - g.since < 4;
    }

    public void grab(Player p, Hit h) {
        if (h.doll.dead) return;
        Location eye = p.getEyeLocation();
        double[] c = h.doll.rd.pos[h.part];
        Grab g = new Grab();
        g.doll = h.doll;
        g.part = h.part;
        double dist = eye.toVector().distance(new Vector(c[0], c[1], c[2]));
        g.distance = Math.max(phys().holdMin, Math.min(phys().holdMax, dist));
        g.since = tick;
        grabs.put(p.getUniqueId(), g);
        h.doll.rd.activate();
        p.playSound(p.getLocation(), Sound.ITEM_ARMOR_EQUIP_LEATHER, SoundCategory.PLAYERS, 0.7f, 1.2f);
    }

    public void release(Player p) { grabs.remove(p.getUniqueId()); }

    public void scroll(Player p, int delta) {
        Grab g = grabs.get(p.getUniqueId());
        if (g != null) g.distance = Math.max(phys().holdMin, Math.min(phys().holdMax, g.distance + delta * 0.5));
    }

    public void throwHeld(Player p) {
        Grab g = grabs.remove(p.getUniqueId());
        if (g == null || g.doll.dead || g.doll.rd.frozen()) return;
        Vector dir = p.getEyeLocation().getDirection();
        Vector pv = p.getVelocity().multiply(20);
        double sp = phys().throwSpeed * 0.75;
        Ragdoll rd = g.doll.rd;
        rd.kick(dir.getX() * sp * 0.5 + pv.getX(), dir.getY() * sp * 0.5 + pv.getY() + 2, dir.getZ() * sp * 0.5 + pv.getZ());
        rd.setVelocity(g.part, dir.getX() * sp + pv.getX(), dir.getY() * sp + pv.getY() + 2, dir.getZ() * sp + pv.getZ());
        rd.activate();
        g.doll.life = Math.max(g.doll.life, 100);
        g.doll.pvStale = true; // скачок скорости от броска — не «удар о землю»
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_PLAYER_ATTACK_SWEEP, SoundCategory.PLAYERS, 0.8f, 0.7f);
    }

    /** Удар по части: импульс в точке попадания луча взгляда. */
    public void punch(Player p, Hit h, double mul) {
        Doll d = h.doll;
        if (d.dead || d.rd.frozen() || tick - d.lastHit < 3) return;
        d.lastHit = tick;
        Location eye = p.getEyeLocation();
        Vector dir = eye.getDirection();
        double t = d.rd.ray(h.part, eye.getX(), eye.getY(), eye.getZ(), dir.getX(), dir.getY(), dir.getZ(), REACH, 0.1);
        double[] c = d.rd.pos[h.part];
        double px = t >= 0 ? eye.getX() + dir.getX() * t : c[0];
        double py = t >= 0 ? eye.getY() + dir.getY() * t : c[1];
        double pz = t >= 0 ? eye.getZ() + dir.getZ() * t : c[2];
        double imp = phys().punchSpeed * mul * Ragdoll.MASS[h.part] * 1.5;
        d.rd.impulse(h.part, dir.getX() * imp, dir.getY() * imp + imp * 0.25, dir.getZ() * imp, px, py, pz);
        double all = phys().punchSpeed * mul * 0.35;
        d.rd.kick(dir.getX() * all, all * 0.4, dir.getZ() * all);
        d.rd.activate();
        d.life = Math.max(d.life, 100);
        d.pvStale = true; // скачок скорости от удара — не «удар о землю»
        d.world.playSound(new Location(d.world, px, py, pz), Sound.ENTITY_PLAYER_ATTACK_STRONG, SoundCategory.PLAYERS, 0.8f, 1.0f);
        d.world.spawnParticle(Particle.CRIT, px, py, pz, 5, 0.1, 0.1, 0.1, 0.1);
    }

    // ------------------------------------------------------------------ тик

    @Override
    public void preStep(long t) {
        tick = t;
        if (dolls.isEmpty()) {
            grabs.clear();
            return;
        }
        Settings c = phys();
        Map<World, List<Player>> playersBy = new IdentityHashMap<>();
        for (Player p : Bukkit.getOnlinePlayers()) playersBy.computeIfAbsent(p.getWorld(), k -> new ArrayList<>()).add(p);
        double park2 = c.parkDistance * c.parkDistance;
        for (Doll d : new ArrayList<>(dolls)) {
            if (--d.life <= 0) { despawn(d, true); continue; }
            List<Player> ps = playersBy.getOrDefault(d.world, List.of());
            boolean near = false;
            for (Player p : ps) {
                double dx = p.getX() - d.x(), dz = p.getZ() - d.z();
                if (dx * dx + dz * dz <= park2) { near = true; break; }
            }
            if (!near) { d.rd.freeze(true); continue; }
            double ext = 3.0 + Math.min(4.0, d.rd.speed(Ragdoll.TORSO) * PhysicsWorld.DT * 2);
            boolean ready = d.rd.pw.collision.require(d.x() - ext, d.y() - ext, d.z() - ext,
                    d.x() + ext, d.y() + ext, d.z() + ext, tick, c.sectionBuilds);
            d.rd.freeze(!ready);
            if (!ready) continue;
            if (c.playerPush) push(d, ps);
        }
        holdStep(c);
    }

    /** Игроки расталкивают куклу телом (части в слое MOVING с коллайдерами игроков не сталкиваются). */
    private void push(Doll d, List<Player> ps) {
        for (Player p : ps) {
            if (p.getGameMode() == org.bukkit.GameMode.SPECTATOR || p.isDead()) continue;
            double px = p.getX(), py = p.getY(), pz = p.getZ();
            double tx = d.x() - px, tz = d.z() - pz;
            if (tx * tx + tz * tz > 6.25) continue;
            Vector pv = p.getVelocity().multiply(20);
            for (int i = 0; i < Ragdoll.N; i++) {
                double[] c = d.rd.pos[i];
                if (c[1] < py - 0.2 || c[1] > py + 1.9) continue;
                double dx = c[0] - px, dz = c[2] - pz;
                double d2 = dx * dx + dz * dz;
                if (d2 > 0.5 * 0.5) continue;
                double dl = Math.sqrt(d2);
                if (dl < 1e-3) { dx = -Math.sin(Math.toRadians(p.getYaw())); dz = Math.cos(Math.toRadians(p.getYaw())); dl = 1; }
                double k = (0.5 - Math.min(0.5, dl)) * 6.0 + 0.5;
                double m = Ragdoll.MASS[i] * 0.5;
                double ix = (dx / dl * k + pv.getX() * 0.5) * m, iz = (dz / dl * k + pv.getZ() * 0.5) * m;
                d.rd.impulse(i, ix, Math.max(0, pv.getY()) * 0.3 * m, iz, c[0], c[1], c[2]);
                d.rd.activate();
            }
        }
    }

    private void holdStep(Settings c) {
        Iterator<Map.Entry<UUID, Grab>> it = grabs.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Grab> e = it.next();
            Grab g = e.getValue();
            Player p = Bukkit.getPlayer(e.getKey());
            if (p == null || !p.isOnline() || g.doll.dead || !p.getWorld().equals(g.doll.world)) {
                it.remove();
                continue;
            }
            Ragdoll rd = g.doll.rd;
            if (rd.frozen()) continue;
            Location eye = p.getEyeLocation();
            Vector t = eye.toVector().add(eye.getDirection().multiply(g.distance));
            double[] cp = rd.pos[g.part];
            double dx = t.getX() - cp[0], dy = t.getY() - cp[1], dz = t.getZ() - cp[2];
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (dist > c.holdBreak + 2.0) {
                it.remove();
                continue;
            }
            double k = c.holdForce * 0.8;
            double vx = dx * k, vy = dy * k, vz = dz * k;
            double sp = Math.sqrt(vx * vx + vy * vy + vz * vz);
            if (sp > c.holdMaxSpeed) {
                double s = c.holdMaxSpeed / sp;
                vx *= s; vy *= s; vz *= s;
            }
            vy += c.gravity * PhysicsWorld.DT * 0.5;
            rd.setVelocity(g.part, vx, vy, vz);
            rd.dampSpin(g.part, 0.7f);
            rd.activate();
            g.doll.life = Math.max(g.doll.life, 100);
        }
    }

    @Override
    public void postStep(long t) {
        if (dolls.isEmpty()) return;
        for (Doll d : new ArrayList<>(dolls)) {
            if (d.rd.frozen()) { d.pvStale = true; continue; }
            if (!d.rd.active() && !Double.isNaN(d.sentPos[Ragdoll.TORSO][0])) { d.pvStale = true; continue; }
            d.rd.readBack();
            if (d.y() < d.world.getMinHeight() - 64) { despawn(d, false); continue; }
            render(d, false);
            impact(d);
        }
        // перестроенные секции (сломали блок под куклой) будят кукол рядом
        for (PhysicsWorld pw : rt.worlds()) {
            List<int[]> rebuilt = pw.collision.rebuilt();
            if (rebuilt.isEmpty()) continue;
            for (int[] s : rebuilt) {
                double x0 = (s[0] << 4) - 2, y0 = (s[1] << 4) - 2, z0 = (s[2] << 4) - 2;
                for (Doll d : dolls) {
                    if (d.rd.pw != pw) continue;
                    if (d.x() >= x0 && d.x() <= x0 + 20 && d.y() >= y0 && d.y() <= y0 + 20 && d.z() >= z0 && d.z() <= z0 + 20) {
                        d.rd.activate();
                    }
                }
            }
        }
    }

    private void impact(Doll d) {
        Vec3 v = d.rd.velocity(Ragdoll.TORSO);
        float vx = v.getX(), vy = v.getY(), vz = v.getZ();
        float ddx = vx - d.pvx, ddy = vy - d.pvy, ddz = vz - d.pvz;
        d.pvx = vx; d.pvy = vy; d.pvz = vz;
        if (d.pvStale) { d.pvStale = false; return; }
        double dv = Math.sqrt(ddx * ddx + ddy * ddy + ddz * ddz);
        if (dv < 5.0 || tick - d.lastImpact < 5 || tick - d.born < 2) return;
        boolean held = false;
        for (Grab g : grabs.values()) if (g.doll == d) { held = true; break; }
        if (held) return;
        d.lastImpact = tick;
        Location at = new Location(d.world, d.x(), d.y(), d.z());
        float vol = (float) Math.min(1.2, dv / 20.0 + 0.2);
        d.world.playSound(at, dv > 11 ? Sound.ENTITY_PLAYER_BIG_FALL : Sound.ENTITY_PLAYER_SMALL_FALL,
                SoundCategory.NEUTRAL, vol, 0.9f + (float) Math.random() * 0.2f);
    }

    private void render(Doll d, boolean force) {
        for (int i = 0; i < Ragdoll.N; i++) {
            double[] c = d.rd.pos[i];
            double[] s = d.sentPos[i];
            Quaternionf q = d.rd.rot[i];
            double mx = c[0] - s[0], my = c[1] - s[1], mz = c[2] - s[2];
            boolean moved = force || Double.isNaN(s[0]) || mx * mx + my * my + mz * mz > 1e-6;
            boolean rotated = force || Math.abs(q.dot(d.sentRot[i])) < 0.99999f;
            if (!moved && !rotated) continue;
            Location loc = new Location(d.world, c[0], c[1], c[2]);
            for (Piece pc : d.pieces) {
                if (pc.part != i) continue;
                if (!pc.entity.isValid()) { despawn(d, false); return; }
                if (moved) pc.entity.teleport(loc);
                if (rotated) {
                    pc.entity.setInterpolationDelay(0);
                    pc.entity.setInterpolationDuration(1);
                    pc.entity.setTransformation(transform(pc, q));
                }
            }
            Interaction hb = d.hitboxes[i];
            if (hb != null && !hb.isValid()) { despawn(d, false); return; }
            if (hb != null) {
                if (rotated) resizeHitbox(d, i, hb, q);
                if (moved || rotated) hb.teleport(new Location(d.world, c[0], c[1] - d.hbSize[i][1] / 2.0, c[2]));
            }
            s[0] = c[0]; s[1] = c[1]; s[2] = c[2];
            d.sentRot[i].set(q);
        }
    }

    /** Хитбокс Interaction — ось-ориентированный: подгоняем под AABB повёрнутого бокса части. */
    private static void resizeHitbox(Doll d, int part, Interaction hb, Quaternionf q) {
        Matrix3f m = new Matrix3f().set(q);
        float[] h = Ragdoll.HALF[part];
        float ex = Math.abs(m.m00) * h[0] + Math.abs(m.m10) * h[1] + Math.abs(m.m20) * h[2];
        float ey = Math.abs(m.m01) * h[0] + Math.abs(m.m11) * h[1] + Math.abs(m.m21) * h[2];
        float ez = Math.abs(m.m02) * h[0] + Math.abs(m.m12) * h[1] + Math.abs(m.m22) * h[2];
        float w = 2f * Math.max(ex, ez) + 0.1f, ht = 2f * ey + 0.1f;
        float[] cur = d.hbSize[part];
        if (Math.abs(cur[0] - w) > 0.06f) { hb.setInteractionWidth(w); cur[0] = w; }
        if (Math.abs(cur[1] - ht) > 0.06f) { hb.setInteractionHeight(ht); cur[1] = ht; }
    }

    // ------------------------------------------------------------------ команда

    /** /alf ragdoll [игрок] — кукла перед admin. */
    public void commandSpawn(Player admin, String name, java.util.function.Consumer<String> reply) {
        Location base = admin.getLocation();
        Vector f = base.getDirection().setY(0);
        if (f.lengthSquared() < 1e-4) f = new Vector(0, 0, 1);
        f.normalize();
        Location feet = base.clone().add(f.clone().multiply(2.5)).add(0, 0.05, 0);
        float yaw = base.getYaw() + 180f;
        ThreadLocalRandom r = ThreadLocalRandom.current();
        Vector spin = new Vector(r.nextGaussian() * 0.4, 0, r.nextGaussian() * 0.4);
        Vector vel = f.clone().multiply(0.3);
        Player target = name == null ? admin : Bukkit.getPlayerExact(name);
        if (target != null) {
            Doll d = spawnPlayer(target.getPlayerProfile(), feet, yaw, vel, spin, cfg.commandLifetimeTicks);
            reply.accept(d != null ? "кукла <white>" + target.getName() + "</white> готова · ПКМ — схватить, ЛКМ — бросить/ударить"
                    : "<red>физика не готова или нет места");
            return;
        }
        reply.accept("ищу скин <white>" + name + "</white>…");
        PlayerProfile profile = Bukkit.createProfile(name);
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            boolean ok;
            try { ok = profile.complete(true); } catch (Throwable t) { ok = false; }
            final boolean found = ok;
            if (!plugin.isEnabled()) return;
            try {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!plugin.isEnabled()) return;
                    World w = feet.isWorldLoaded() ? feet.getWorld() : null;
                    if (w == null || Bukkit.getWorld(w.getUID()) != w) {
                        reply.accept("<red>мир выгружен — кукла не создана");
                        return;
                    }
                    Doll d = spawnPlayer(profile, feet, yaw, vel, spin, cfg.commandLifetimeTicks);
                    reply.accept(d == null ? "<red>физика не готова или нет места"
                            : "кукла <white>" + name + "</white> готова" + (found ? "" : " (скин не найден — Стив)"));
                });
            } catch (RuntimeException ex) {
                // плагин выключили, пока шёл запрос профиля
            }
        });
    }
}
