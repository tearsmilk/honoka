package dev.tearsmilk.alfheim.block;

import com.github.stephengold.joltjni.Quat;
import com.github.stephengold.joltjni.RVec3;
import com.github.stephengold.joltjni.Vec3;
import com.github.stephengold.joltjni.enumerate.EActivation;
import dev.tearsmilk.alfheim.Settings;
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
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Все физблоки сервера: создание, тик, захват/бросок, рендер, удары. */
public final class BlockManager {
    public static final String TAG = "alfheim";
    private static final Vector3f ONE = new Vector3f(1f, 1f, 1f);
    private static final Quaternionf IDENT = new Quaternionf();

    private final JavaPlugin plugin;
    private final PhysicsRuntime rt;
    private final List<PhysBlock> blocks = new ArrayList<>();
    private final Map<UUID, PhysBlock> byEntity = new HashMap<>();
    private final Map<UUID, Hold> holds = new HashMap<>();
    private final List<PhysicsModule> modules = new ArrayList<>();
    private int nextId;
    private long tick;

    private final RVec3 tmpPos = new RVec3();
    private final Quat tmpRot = new Quat();
    private final Vec3 tmpVel = new Vec3();
    private double[] pushPoints = new double[96];

    static final class Hold {
        PhysBlock pb;
        double distance;
        long since;
    }

    /** Защита от двойного клика: клиент шлёт и клик по сущности, и клик в воздух. */
    public boolean justGrabbed(Player p) {
        Hold h = holds.get(p.getUniqueId());
        return h != null && tick - h.since < 4;
    }

    public BlockManager(JavaPlugin plugin, PhysicsRuntime rt) {
        this.plugin = plugin;
        this.rt = rt;
    }

    private Settings cfg() { return rt.cfg(); }

    // ------------------------------------------------------------------ модули

    /** Подключить модуль: preStep — перед шагом Jolt, postStep — после, в том же тике. */
    public void addModule(PhysicsModule m) {
        if (m != null && !modules.contains(m)) modules.add(m);
    }

    public void removeModule(PhysicsModule m) { modules.remove(m); }

    // ------------------------------------------------------------------ общий захват

    private final List<java.util.function.Predicate<Player>> holdChecks = new ArrayList<>();

    /** Модуль сообщает, держит ли игрок его объект (рэгдолл, структуру, верёвку…). */
    public void addHoldCheck(java.util.function.Predicate<Player> check) { holdChecks.add(check); }

    /** Держит ли игрок что-либо в любом модуле (включая физблоки). */
    public boolean isBusy(Player p) {
        if (isHolding(p)) return true;
        for (java.util.function.Predicate<Player> c : holdChecks) {
            try { if (c.test(p)) return true; } catch (Throwable ignored) {}
        }
        return false;
    }

    /** Остановить модули (до solidifyAll и остановки физики). */
    public void shutdownModules() {
        for (PhysicsModule m : new ArrayList<>(modules)) {
            try {
                m.shutdown();
            } catch (Throwable t) {
                plugin.getLogger().log(java.util.logging.Level.WARNING, "ошибка остановки модуля " + m.getClass().getSimpleName(), t);
            }
        }
        modules.clear();
    }

    private void runModules(boolean pre) {
        for (int i = 0; i < modules.size(); i++) {
            PhysicsModule m = modules.get(i);
            try {
                if (pre) m.preStep(tick); else m.postStep(tick);
            } catch (Throwable t) {
                plugin.getLogger().log(java.util.logging.Level.SEVERE, "ошибка модуля " + m.getClass().getSimpleName(), t);
            }
        }
    }

    public int count() { return blocks.size(); }
    public long currentTick() { return tick; }
    public List<PhysBlock> blocks() { return blocks; }

    // ------------------------------------------------------------------ создание

    /** Создать физблок с центром в (x,y,z). Скорости — блоки/с. */
    public PhysBlock spawn(World w, double x, double y, double z, BlockData data,
                           Vector vel, Vector spin) {
        if (!rt.ready() || blocks.size() >= cfg().maxBlocks) return null;
        if (data.getMaterial().isAir() || !data.getMaterial().isBlock()) return null;
        PhysicsWorld pw = rt.world(w);
        PhysBlock pb = new PhysBlock(nextId++, pw, data);
        PhysicsWorld.BodySpec s = new PhysicsWorld.BodySpec();
        s.shape = rt.unitBox();
        s.x = x; s.y = y; s.z = z;
        if (vel != null) { s.vx = (float) vel.getX(); s.vy = (float) vel.getY(); s.vz = (float) vel.getZ(); }
        if (spin != null) { s.wx = (float) spin.getX(); s.wy = (float) spin.getY(); s.wz = (float) spin.getZ(); }
        s.mass = pb.mat.mass();
        s.friction = pb.mat.friction();
        s.restitution = pb.mat.restitution();
        s.pushable = true;
        pb.body = pw.createBody(s, cfg());
        if (pb.body < 0) return null;
        pb.x = x; pb.y = y; pb.z = z;
        pb.born = tick;
        Location loc = new Location(w, x, y, z);
        pb.display = w.spawn(loc, BlockDisplay.class, d -> {
            d.setBlock(data);
            d.setPersistent(false);
            d.addScoreboardTag(TAG);
            d.setTeleportDuration(1);
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(1);
            d.setTransformation(new Transformation(new Vector3f(-0.5f, -0.5f, -0.5f), new Quaternionf(), ONE, new Quaternionf()));
        });
        pb.hitbox = w.spawn(loc.clone().subtract(0, 0.5, 0), Interaction.class, i -> {
            i.setInteractionWidth(1.0f);
            i.setInteractionHeight(1.0f);
            i.setResponsive(true);
            i.setPersistent(false);
            i.addScoreboardTag(TAG);
        });
        blocks.add(pb);
        byEntity.put(pb.display.getUniqueId(), pb);
        byEntity.put(pb.hitbox.getUniqueId(), pb);
        return pb;
    }

    /** Превратить блок мира в физблок (блок становится воздухом, без дропа). */
    public PhysBlock convert(Block b, Vector vel, Vector spin) {
        Material m = b.getType();
        if (m.isAir() || !m.isSolid() || m.getHardness() < 0) return null;
        if (b.getState() instanceof org.bukkit.block.TileState) return null;
        BlockData data = b.getBlockData().clone();
        PhysBlock pb = spawn(b.getWorld(), b.getX() + 0.5, b.getY() + 0.5, b.getZ() + 0.5, data, vel, spin);
        if (pb == null) return null;
        b.setType(Material.AIR, false);
        rt.world(b.getWorld()).collision.markDirtyBlock(b.getX(), b.getY(), b.getZ());
        return pb;
    }

    public PhysBlock byEntity(Entity e) { return e == null ? null : byEntity.get(e.getUniqueId()); }

    // ------------------------------------------------------------------ удаление

    public void remove(PhysBlock pb) {
        if (pb.holder != null) holds.remove(pb.holder);
        pb.holder = null;
        pb.pw.removeBody(pb.body);
        pb.body = -1;
        if (pb.display != null) { byEntity.remove(pb.display.getUniqueId()); pb.display.remove(); }
        if (pb.hitbox != null) { byEntity.remove(pb.hitbox.getUniqueId()); pb.hitbox.remove(); }
        blocks.remove(pb);
    }

    /** Вернуть физблок в мир настоящим блоком (или дропнуть предметом). */
    public void solidify(PhysBlock pb) {
        World w = pb.pw.world;
        int bx = (int) Math.floor(pb.x), by = (int) Math.floor(pb.y), bz = (int) Math.floor(pb.z);
        boolean placed = false;
        if (w.isChunkLoaded(bx >> 4, bz >> 4)) {
            for (int dy = 0; dy <= 2 && !placed; dy++) {
                int yy = by + dy;
                if (yy < w.getMinHeight() || yy >= w.getMaxHeight()) continue;
                Block b = w.getBlockAt(bx, yy, bz);
                if (b.getType().isAir() || b.isReplaceable()) {
                    b.setBlockData(pb.data, false);
                    rt.world(w).collision.markDirtyBlock(bx, yy, bz);
                    placed = true;
                }
            }
            if (!placed) {
                Material m = pb.data.getMaterial();
                if (m.isItem()) w.dropItemNaturally(new Location(w, pb.x, pb.y, pb.z), new ItemStack(m));
            }
        }
        remove(pb);
    }

    public void solidifyAll() {
        for (PhysBlock pb : new ArrayList<>(blocks)) solidify(pb);
    }

    public void clear() {
        for (PhysBlock pb : new ArrayList<>(blocks)) remove(pb);
    }

    public void solidifyChunk(World w, int cx, int cz) {
        for (PhysBlock pb : new ArrayList<>(blocks)) {
            if (pb.pw.world.equals(w) && ((int) Math.floor(pb.x) >> 4) == cx && ((int) Math.floor(pb.z) >> 4) == cz) {
                solidify(pb);
            }
        }
    }

    public void removeWorld(World w) {
        for (PhysBlock pb : new ArrayList<>(blocks)) if (pb.pw.world.equals(w)) remove(pb);
    }

    // ------------------------------------------------------------------ захват

    public boolean isHolding(Player p) { return holds.containsKey(p.getUniqueId()); }

    public PhysBlock held(Player p) {
        Hold h = holds.get(p.getUniqueId());
        return h == null ? null : h.pb;
    }

    public boolean grab(Player p, PhysBlock pb) {
        if (pb.holder != null) return false;
        release(p);
        Hold h = new Hold();
        h.pb = pb;
        h.distance = Math.max(cfg().holdMin, Math.min(cfg().holdMax, p.getEyeLocation().toVector()
                .distance(new Vector(pb.x, pb.y, pb.z))));
        h.since = tick;
        pb.holder = p.getUniqueId();
        holds.put(p.getUniqueId(), h);
        wake(pb);
        p.playSound(p.getLocation(), Sound.ITEM_ARMOR_EQUIP_LEATHER, SoundCategory.PLAYERS, 0.6f, 1.6f);
        return true;
    }

    public PhysBlock release(Player p) {
        Hold h = holds.remove(p.getUniqueId());
        if (h == null) return null;
        h.pb.holder = null;
        return h.pb;
    }

    public void throwHeld(Player p) {
        PhysBlock pb = release(p);
        if (pb == null || pb.body < 0) return;
        Vector dir = p.getEyeLocation().getDirection();
        double sp = cfg().throwSpeed / Math.max(1.0, Math.sqrt(pb.mat.mass()) * 0.6);
        Vector pv = p.getVelocity().multiply(20);
        Vector v = dir.multiply(sp).add(pv);
        ThreadLocalRandom r = ThreadLocalRandom.current();
        pb.pw.bi.setLinearVelocity(pb.body, (float) v.getX(), (float) v.getY(), (float) v.getZ());
        pb.pw.bi.setAngularVelocity(pb.body, (float) r.nextGaussian() * 4f, (float) r.nextGaussian() * 4f, (float) r.nextGaussian() * 4f);
        wake(pb);
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_WITCH_THROW, SoundCategory.PLAYERS, 0.8f, 0.7f);
    }

    public void scroll(Player p, int delta) {
        Hold h = holds.get(p.getUniqueId());
        if (h == null) return;
        h.distance = Math.max(cfg().holdMin, Math.min(cfg().holdMax, h.distance + delta * 0.5));
    }

    /** Удар: импульс в точке попадания луча взгляда — блок крутится правильно. */
    public void punch(Player p, PhysBlock pb, double speedMul) {
        if (pb.body < 0) return;
        Vector eye = p.getEyeLocation().toVector();
        Vector dir = p.getEyeLocation().getDirection();
        BoundingBox bb = new BoundingBox(pb.x - 0.5, pb.y - 0.5, pb.z - 0.5, pb.x + 0.5, pb.y + 0.5, pb.z + 0.5);
        RayTraceResult hit = bb.rayTrace(eye, dir, 8.0);
        Vector point = hit != null ? hit.getHitPosition() : new Vector(pb.x, pb.y, pb.z);
        double imp = cfg().punchSpeed * speedMul * pb.mat.mass();
        Vector j = dir.clone().multiply(imp).add(new Vector(0, imp * 0.25, 0));
        pb.pw.bi.addImpulse(pb.body, (float) j.getX(), (float) j.getY(), (float) j.getZ(),
                point.getX(), point.getY(), point.getZ());
        wake(pb);
        pb.lastHit = tick;
        World w = pb.pw.world;
        w.playSound(new Location(w, point.getX(), point.getY(), point.getZ()),
                pb.data.getSoundGroup().getHitSound(), SoundCategory.BLOCKS, 1f, 0.8f);
        w.spawnParticle(Particle.BLOCK, point.getX(), point.getY(), point.getZ(), 6, 0.1, 0.1, 0.1, 0, pb.data);
    }

    /** Радиальный импульс (взрыв, ударная волна). */
    public void blast(World w, double cx, double cy, double cz, double radius, double strength) {
        double r2 = radius * radius;
        for (PhysBlock pb : blocks) {
            if (pb.body < 0 || !pb.pw.world.equals(w)) continue;
            double dx = pb.x - cx, dy = pb.y - cy, dz = pb.z - cz;
            double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 > r2) continue;
            double d = Math.sqrt(d2) + 1e-3;
            double f = strength * (1.0 - d / radius) * pb.mat.mass();
            double k = f / d;
            ThreadLocalRandom r = ThreadLocalRandom.current();
            pb.pw.bi.addImpulse(pb.body, (float) (dx * k), (float) (dy * k + f * 0.35), (float) (dz * k),
                    pb.x + r.nextDouble(-0.4, 0.4), pb.y + r.nextDouble(-0.4, 0.4), pb.z + r.nextDouble(-0.4, 0.4));
            wake(pb);
        }
    }

    void wake(PhysBlock pb) {
        if (pb.body >= 0) {
            pb.pw.bi.activateBody(pb.body);
            pb.asleep = false;
            pb.parked = false;
        }
    }

    // ------------------------------------------------------------------ тик

    public void tick() {
        if (!rt.ready()) return;
        tick++;
        Settings c = cfg();
        for (PhysicsWorld pw : rt.worlds()) pw.beginTick();

        // распределить игроков по мирам один раз
        Map<World, List<Player>> playersBy = new IdentityHashMap<>();
        for (Player p : Bukkit.getOnlinePlayers()) playersBy.computeIfAbsent(p.getWorld(), k -> new ArrayList<>()).add(p);

        holdStep(c);

        double park2 = c.parkDistance * c.parkDistance;
        for (PhysBlock pb : blocks) {
            if (pb.body < 0) continue;
            List<Player> ps = playersBy.get(pb.pw.world);
            boolean near = c.parkDistance <= 0;
            if (!near && ps != null) {
                for (Player p : ps) {
                    double dx = p.getX() - pb.x, dz = p.getZ() - pb.z;
                    if (dx * dx + dz * dz <= park2) { near = true; break; }
                }
            }
            if (!near) {
                if (!pb.parked) {
                    pb.pw.bi.deactivateBody(pb.body);
                    pb.parked = true;
                }
                continue;
            }
            if (pb.parked) {
                pb.parked = false;
                pb.pw.bi.activateBody(pb.body);
            }
            pb.asleep = !pb.waiting && !pb.pw.bi.isActive(pb.body);
            double ext = 1.5 + Math.min(4.0, pb.speed() * PhysicsWorld.DT * 2);
            boolean ready = pb.pw.collision.require(pb.x - ext, pb.y - ext, pb.z - ext,
                    pb.x + ext, pb.y + ext, pb.z + ext, tick, c.sectionBuilds);
            if (!ready) {
                if (!pb.waiting) {
                    pb.waiting = true;
                    pb.pw.bi.deactivateBody(pb.body);
                }
            } else if (pb.waiting) {
                pb.waiting = false;
                pb.pw.bi.activateBody(pb.body);
            }
            pb.pvx = pb.vx; pb.pvy = pb.vy; pb.pvz = pb.vz;
        }

        // коллайдеры игроков
        for (PhysicsWorld pw : rt.worlds()) {
            int n = 0;
            for (PhysBlock pb : blocks) {
                if (pb.pw != pw || pb.parked) continue;
                if ((n + 1) * 3 > pushPoints.length) pushPoints = java.util.Arrays.copyOf(pushPoints, pushPoints.length * 2);
                pushPoints[n * 3] = pb.x; pushPoints[n * 3 + 1] = pb.y; pushPoints[n * 3 + 2] = pb.z;
                n++;
            }
            List<Player> ps = playersBy.getOrDefault(pw.world, List.of());
            pw.players.update(ps, pushPoints, n, tick, c.playerPush);
        }

        runModules(true);

        for (PhysicsWorld pw : rt.worlds()) pw.step(c);

        // чтение результатов и рендер
        for (PhysBlock pb : new ArrayList<>(blocks)) {
            if (pb.body < 0 || pb.parked || pb.waiting) continue;
            if (pb.asleep && !pb.pw.bi.isActive(pb.body)) continue;
            readBack(pb);
            if (pb.y < pb.pw.world.getMinHeight() - 64) { remove(pb); continue; }
            render(pb);
            impact(pb, c);
        }

        // перестроенные секции будят соседние тела (сломали блок под ними)
        for (PhysicsWorld pw : rt.worlds()) {
            List<int[]> rebuilt = pw.collision.rebuilt();
            if (rebuilt.isEmpty()) continue;
            for (int[] s : rebuilt) {
                double x0 = (s[0] << 4) - 1, y0 = (s[1] << 4) - 1, z0 = (s[2] << 4) - 1;
                for (PhysBlock pb : blocks) {
                    if (pb.pw != pw || pb.body < 0 || !pb.asleep) continue;
                    if (pb.x >= x0 && pb.x <= x0 + 18 && pb.y >= y0 && pb.y <= y0 + 18 && pb.z >= z0 && pb.z <= z0 + 18) {
                        wake(pb);
                    }
                }
            }
            pw.collision.verify(tick, c.sectionVerify, 200);
            if (tick % 20 == 0) pw.collision.evict(tick, c.sectionIdle);
        }

        runModules(false);
    }

    private void holdStep(Settings c) {
        Iterator<Map.Entry<UUID, Hold>> it = holds.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Hold> e = it.next();
            Hold h = e.getValue();
            Player p = Bukkit.getPlayer(e.getKey());
            PhysBlock pb = h.pb;
            if (p == null || !p.isOnline() || pb.body < 0 || !p.getWorld().equals(pb.pw.world)) {
                pb.holder = null;
                it.remove();
                continue;
            }
            Location eye = p.getEyeLocation();
            Vector t = eye.toVector().add(eye.getDirection().multiply(h.distance));
            double dx = t.getX() - pb.x, dy = t.getY() - pb.y, dz = t.getZ() - pb.z;
            double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (d > c.holdBreak) {
                pb.holder = null;
                it.remove();
                continue;
            }
            double k = c.holdForce / Math.max(1.0, Math.sqrt(pb.mat.mass()) * 0.5);
            double vx = dx * k, vy = dy * k, vz = dz * k;
            double sp = Math.sqrt(vx * vx + vy * vy + vz * vz);
            if (sp > c.holdMaxSpeed) {
                double s = c.holdMaxSpeed / sp;
                vx *= s; vy *= s; vz *= s;
            }
            // компенсация гравитации на шаг
            vy += c.gravity * PhysicsWorld.DT * 0.5;
            pb.pw.bi.setLinearVelocity(pb.body, (float) vx, (float) vy, (float) vz);
            pb.pw.bi.getAngularVelocity(pb.body, tmpVel);
            pb.pw.bi.setAngularVelocity(pb.body, tmpVel.getX() * 0.6f, tmpVel.getY() * 0.6f, tmpVel.getZ() * 0.6f);
            wake(pb);
        }
    }

    private void readBack(PhysBlock pb) {
        pb.pw.bi.getPositionAndRotation(pb.body, tmpPos, tmpRot);
        pb.x = tmpPos.xx();
        pb.y = tmpPos.yy();
        pb.z = tmpPos.zz();
        pb.rot.set(tmpRot.getX(), tmpRot.getY(), tmpRot.getZ(), tmpRot.getW());
        pb.pw.bi.getLinearVelocity(pb.body, tmpVel);
        pb.vx = tmpVel.getX();
        pb.vy = tmpVel.getY();
        pb.vz = tmpVel.getZ();
    }

    private void render(PhysBlock pb) {
        BlockDisplay d = pb.display;
        if (d == null || !d.isValid()) { remove(pb); return; }
        double mx = pb.x - pb.sentX, my = pb.y - pb.sentY, mz = pb.z - pb.sentZ;
        boolean moved = Double.isNaN(pb.sentX) || mx * mx + my * my + mz * mz > 1e-6;
        boolean rotated = Math.abs(pb.rot.dot(pb.sentRot)) < 0.99999f;
        if (moved) {
            World w = pb.pw.world;
            d.teleport(new Location(w, pb.x, pb.y, pb.z));
            if (pb.hitbox != null && pb.hitbox.isValid()) pb.hitbox.teleport(new Location(w, pb.x, pb.y - 0.5, pb.z));
            pb.sentX = pb.x; pb.sentY = pb.y; pb.sentZ = pb.z;
        }
        if (rotated) {
            Quaternionf q = new Quaternionf(pb.rot);
            Vector3f tr = q.transform(new Vector3f(-0.5f, -0.5f, -0.5f));
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(1);
            d.setTransformation(new Transformation(tr, q, ONE, new Quaternionf(IDENT)));
            pb.sentRot.set(pb.rot);
        }
    }

    private void impact(PhysBlock pb, Settings c) {
        float dvx = pb.vx - pb.pvx, dvy = pb.vy - pb.pvy, dvz = pb.vz - pb.pvz;
        double dv = Math.sqrt(dvx * dvx + dvy * dvy + dvz * dvz);
        // гравитация и удержание дают «ложный» Δv — убираем шум
        if (pb.holder == null && dv >= c.impactThreshold && tick - pb.lastImpact >= 4 && tick - pb.born > 2) {
            pb.lastImpact = tick;
            World w = pb.pw.world;
            Location at = new Location(w, pb.x, pb.y, pb.z);
            float vol = (float) Math.min(1.5, dv / 20.0 + 0.2);
            w.playSound(at, pb.data.getSoundGroup().getPlaceSound(), SoundCategory.BLOCKS, vol, 0.7f + (float) Math.random() * 0.3f);
            w.spawnParticle(Particle.BLOCK, at, (int) Math.min(24, 4 + dv), 0.35, 0.35, 0.35, 0, pb.data);
        }
        // быстрые блоки бьют существ
        double sp = pb.speed();
        if (sp > 10 && pb.holder == null) {
            for (Entity e : pb.pw.world.getNearbyEntities(new BoundingBox(pb.x - 0.9, pb.y - 0.9, pb.z - 0.9, pb.x + 0.9, pb.y + 0.9, pb.z + 0.9))) {
                if (!(e instanceof LivingEntity le) || e.getScoreboardTags().contains(TAG)) continue;
                if (le instanceof Player pl && (pl.getGameMode() == org.bukkit.GameMode.CREATIVE || pl.getGameMode() == org.bukkit.GameMode.SPECTATOR)) continue;
                if (le.getNoDamageTicks() > 0) continue;
                double dmg = Math.min(20.0, (sp - 8) * 0.35 * Math.sqrt(pb.mat.mass()));
                le.damage(dmg);
                le.setVelocity(le.getVelocity().add(new Vector(pb.vx, pb.vy * 0.5 + 4, pb.vz).multiply(0.03 * Math.sqrt(pb.mat.mass()))));
            }
        }
    }

    // ------------------------------------------------------------------ утилиты

    public void cleanupStray() {
        for (World w : Bukkit.getWorlds()) {
            for (Entity e : w.getEntities()) {
                if (e.getScoreboardTags().contains(TAG) && !byEntity.containsKey(e.getUniqueId())) e.remove();
            }
        }
    }

    public int sleeping() {
        int n = 0;
        for (PhysBlock pb : blocks) if (pb.asleep) n++;
        return n;
    }

    public void removePlayer(UUID id) {
        Hold h = holds.remove(id);
        if (h != null) h.pb.holder = null;
        for (PhysicsWorld pw : rt.worlds()) pw.players.remove(id);
    }

    public void activate(PhysBlock pb) {
        if (pb.body >= 0) pb.pw.bi.activateBody(pb.body);
    }

    @SuppressWarnings("unused")
    private static EActivation act(boolean b) { return b ? EActivation.Activate : EActivation.DontActivate; }
}
