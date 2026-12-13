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
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return null;
        if (y < w.getMinHeight() - 32 || y > w.getMaxHeight() + 256) return null;
        if (!w.getWorldBorder().isInside(new Location(w, x, y, z))) return null;
        if (!finite(vel) || !finite(spin)) return null;
        PhysicsWorld pw = rt.world(w);
        if (pw == null) return null;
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
        try {
            spawnEntities(pb, w, loc, data);
        } catch (Throwable t) {
            // тело уже в Jolt — не оставляем его сиротой
            if (pb.display != null) pb.display.remove();
            if (pb.hitbox != null) pb.hitbox.remove();
            pw.removeBody(pb.body);
            pb.body = -1;
            plugin.getLogger().log(java.util.logging.Level.WARNING, "не удалось создать физблок", t);
            return null;
        }
        if (pb.display == null || pb.hitbox == null) {
            if (pb.display != null) pb.display.remove();
            if (pb.hitbox != null) pb.hitbox.remove();
            pw.removeBody(pb.body);
            pb.body = -1;
            return null;
        }
        blocks.add(pb);
        byEntity.put(pb.display.getUniqueId(), pb);
        byEntity.put(pb.hitbox.getUniqueId(), pb);
        return pb;
    }

    private static boolean finite(Vector v) {
        return v == null || (Double.isFinite(v.getX()) && Double.isFinite(v.getY()) && Double.isFinite(v.getZ()));
    }

    private void spawnEntities(PhysBlock pb, World w, Location loc, BlockData data) {
        pb.display = w.spawn(loc, BlockDisplay.class, d -> {
            d.setBlock(data);
            d.setPersistent(false);
            d.addScoreboardTag(TAG);
            d.setTeleportDuration(1);
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(1);
            d.setTransformation(new Transformation(new Vector3f(-0.5f, -0.5f, -0.5f), new Quaternionf(), ONE, new Quaternionf()));
        });
        pb.hitbox = spawnHitbox(w, loc.getX(), loc.getY(), loc.getZ());
    }

    private Interaction spawnHitbox(World w, double x, double y, double z) {
        return w.spawn(new Location(w, x, y - 0.5, z), Interaction.class, i -> {
            i.setInteractionWidth(1.0f);
            i.setInteractionHeight(1.0f);
            i.setResponsive(true);
            i.setPersistent(false);
            i.addScoreboardTag(TAG);
        });
    }

    /** Превратить блок мира в физблок (блок становится воздухом, без дропа). */
    public PhysBlock convert(Block b, Vector vel, Vector spin) {
        Material m = b.getType();
        if (m.isAir() || !m.isSolid() || m.getHardness() < 0) return null;
        if (b.getState() instanceof org.bukkit.block.TileState) return null;
        BlockData data = b.getBlockData().clone();
        PhysBlock pb = spawn(b.getWorld(), b.getX() + 0.5, b.getY() + 0.5, b.getZ() + 0.5, data, vel, spin);
        if (pb == null) return null;
        pb.fromWorld = true;
        b.setType(Material.AIR, false);
        { PhysicsWorld dw = rt.existing(b.getWorld()); if (dw != null) dw.collision.markDirtyBlock(b.getX(), b.getY(), b.getZ()); }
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

    /**
     * Вернуть физблок в мир настоящим блоком. Никогда не удаляет молча: выгруженный чанк
     * грузится синхронно; если в клетке и двух над ней нет места — ищет свободную клетку
     * по столбцу, и только если столбец целиком занят — дропает предмет.
     */
    public void solidify(PhysBlock pb) {
        World w = pb.pw.world;
        int bx = (int) Math.floor(pb.x), bz = (int) Math.floor(pb.z);
        int minY = w.getMinHeight(), maxY = w.getMaxHeight() - 1;
        int by = Math.max(minY, Math.min(maxY, (int) Math.floor(pb.y)));
        try {
            if (!w.isChunkLoaded(bx >> 4, bz >> 4)) w.getChunkAt(bx >> 4, bz >> 4);
            Block target = null;
            for (int dy = 0; dy <= 2 && target == null; dy++) {
                int yy = by + dy;
                if (yy > maxY) break;
                Block b = w.getBlockAt(bx, yy, bz);
                if (b.getType().isAir() || b.isReplaceable()) target = b;
            }
            for (int yy = by + 3; yy <= maxY && target == null; yy++) {
                Block b = w.getBlockAt(bx, yy, bz);
                if (b.getType().isAir()) target = b;
            }
            for (int yy = by - 1; yy >= minY && target == null; yy--) {
                Block b = w.getBlockAt(bx, yy, bz);
                if (b.getType().isAir()) target = b;
            }
            if (target != null) {
                target.setBlockData(pb.data, false);
                { PhysicsWorld dw = rt.existing(w); if (dw != null) dw.collision.markDirtyBlock(target.getX(), target.getY(), target.getZ()); }
            } else {
                Material m = pb.data.getMaterial();
                plugin.getLogger().warning("физблок " + m + " в " + w.getName() + " " + bx + "," + by + "," + bz
                        + ": нет места в столбце, выдан предметом");
                if (m.isItem()) w.dropItemNaturally(new Location(w, pb.x, by + 0.5, pb.z), new ItemStack(m));
            }
        } catch (Throwable t) {
            plugin.getLogger().log(java.util.logging.Level.WARNING, "не удалось вернуть физблок " + pb.data.getMaterial()
                    + " в " + w.getName() + " " + bx + "," + by + "," + bz, t);
        }
        remove(pb);
    }

    /**
     * Игрок (shift+ПКМ) ставит физблок обратно: только в воздух (клетка и две над ней),
     * с событием BlockPlaceEvent для защиты регионов, без дропа при нехватке места.
     */
    public boolean solidifyBy(Player p, PhysBlock pb) {
        if (pb.body < 0 || pb.holder != null) return false;
        World w = pb.pw.world;
        int bx = (int) Math.floor(pb.x), by = (int) Math.floor(pb.y), bz = (int) Math.floor(pb.z);
        if (!w.isChunkLoaded(bx >> 4, bz >> 4)) return false;
        for (int dy = 0; dy <= 2; dy++) {
            int yy = by + dy;
            if (yy < w.getMinHeight() || yy >= w.getMaxHeight()) continue;
            Block b = w.getBlockAt(bx, yy, bz);
            if (!b.getType().isAir()) continue;
            org.bukkit.block.BlockState replaced = b.getState();
            b.setBlockData(pb.data, false);
            org.bukkit.event.block.BlockPlaceEvent ev = new org.bukkit.event.block.BlockPlaceEvent(b, replaced,
                    b.getRelative(org.bukkit.block.BlockFace.DOWN), p.getInventory().getItemInMainHand(), p, true,
                    org.bukkit.inventory.EquipmentSlot.HAND);
            Bukkit.getPluginManager().callEvent(ev);
            if (ev.isCancelled() || !ev.canBuild()) {
                replaced.update(true, false);
                return false;
            }
            { PhysicsWorld dw = rt.existing(w); if (dw != null) dw.collision.markDirtyBlock(bx, yy, bz); }
            w.playSound(b.getLocation().add(0.5, 0.5, 0.5), pb.data.getSoundGroup().getPlaceSound(), SoundCategory.BLOCKS, 1f, 0.9f);
            remove(pb);
            return true;
        }
        return false;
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

    /** Вернуть в мир все физблоки мира (выгрузка мира: чанки ещё загружены). */
    public void solidifyWorld(World w) {
        for (PhysBlock pb : new ArrayList<>(blocks)) if (pb.pw.world.equals(w)) solidify(pb);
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
        touch(pb, p);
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
        float wx = (float) r.nextGaussian() * 4f, wy = (float) r.nextGaussian() * 4f, wz = (float) r.nextGaussian() * 4f;
        if (pb.frozenBody) {
            // замороженное тело не будим: скорость применится при разморозке
            pb.fvx = (float) v.getX(); pb.fvy = (float) v.getY(); pb.fvz = (float) v.getZ();
            pb.fwx = wx; pb.fwy = wy; pb.fwz = wz;
        } else {
            pb.pw.bi.setLinearVelocity(pb.body, (float) v.getX(), (float) v.getY(), (float) v.getZ());
            pb.pw.bi.setAngularVelocity(pb.body, wx, wy, wz);
        }
        touch(pb, p);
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
        impulse(pb, j.getX(), j.getY(), j.getZ(), point.getX(), point.getY(), point.getZ());
        wake(pb);
        touch(pb, p);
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
            impulse(pb, dx * k, dy * k + f * 0.35, dz * k,
                    pb.x + r.nextDouble(-0.4, 0.4), pb.y + r.nextDouble(-0.4, 0.4), pb.z + r.nextDouble(-0.4, 0.4));
            wake(pb);
        }
    }

    /** Разбудить тело. Замороженные (parked/waiting) не будим — их размораживает только tick(). */
    void wake(PhysBlock pb) {
        if (pb.body < 0 || pb.frozenBody || pb.parked || pb.waiting) return;
        pb.pw.bi.activateBody(pb.body);
        pb.asleep = false;
    }

    private void touch(PhysBlock pb, Player p) {
        pb.lastToucher = p.getUniqueId();
        pb.lastTouch = tick;
    }

    /** Импульс в точке; замороженному телу — только в сохранённую линейную скорость (без пробуждения). */
    private void impulse(PhysBlock pb, double jx, double jy, double jz, double px, double py, double pz) {
        if (pb.frozenBody) {
            float m = Math.max(1e-3f, pb.mat.mass());
            pb.fvx += (float) (jx / m); pb.fvy += (float) (jy / m); pb.fvz += (float) (jz / m);
            return;
        }
        pb.pw.bi.addImpulse(pb.body, (float) jx, (float) jy, (float) jz, px, py, pz);
    }

    /**
     * Заморозить тело (parked/waiting). Jolt при деактивации обнуляет скорости, поэтому
     * сохраняем их; если тело кто-то разбудил (Jolt сам будит на AddImpulse/SetLinearVelocity),
     * снова гасим и добавляем набранную скорость к сохранённой.
     */
    private void freeze(PhysBlock pb) {
        var bi = pb.pw.bi;
        if (!pb.frozenBody) {
            pb.frozenBody = true;
            pb.fvx = pb.fvy = pb.fvz = pb.fwx = pb.fwy = pb.fwz = 0f;
        }
        pb.asleep = false;
        if (!bi.isActive(pb.body)) return;
        bi.getLinearVelocity(pb.body, tmpVel);
        pb.fvx += tmpVel.getX(); pb.fvy += tmpVel.getY(); pb.fvz += tmpVel.getZ();
        bi.getAngularVelocity(pb.body, tmpVel);
        pb.fwx += tmpVel.getX(); pb.fwy += tmpVel.getY(); pb.fwz += tmpVel.getZ();
        bi.deactivateBody(pb.body);
    }

    /** Разморозить тело и вернуть сохранённые скорости (без ложного удара). */
    private void thaw(PhysBlock pb) {
        if (!pb.frozenBody) return;
        pb.frozenBody = false;
        var bi = pb.pw.bi;
        bi.activateBody(pb.body);
        bi.setLinearVelocity(pb.body, pb.fvx, pb.fvy, pb.fvz);
        bi.setAngularVelocity(pb.body, pb.fwx, pb.fwy, pb.fwz);
        pb.vx = pb.pvx = pb.fvx; pb.vy = pb.pvy = pb.fvy; pb.vz = pb.pvz = pb.fvz;
        pb.fvx = pb.fvy = pb.fvz = pb.fwx = pb.fwy = pb.fwz = 0f;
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
            // состояние проверяется каждый тик, а не только на переходе: тело могли разбудить
            if (!near) {
                pb.parked = true;
                freeze(pb);
                continue;
            }
            pb.parked = false;
            double ext = 1.5 + Math.min(4.0, pb.speed() * PhysicsWorld.DT * 2);
            boolean ready = pb.pw.collision.require(pb.x - ext, pb.y - ext, pb.z - ext,
                    pb.x + ext, pb.y + ext, pb.z + ext, tick, c.sectionBuilds);
            if (!ready) {
                pb.waiting = true;
                freeze(pb);
                continue;
            }
            pb.waiting = false;
            thaw(pb);
            pb.asleep = !pb.pw.bi.isActive(pb.body);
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

        // база для impact(): скорость прямо перед шагом (после бросков/ударов/модулей);
        // модули могли разбудить замороженные тела — гасим снова
        for (PhysBlock pb : blocks) {
            if (pb.body < 0) continue;
            if (pb.frozenBody) { freeze(pb); continue; }
            pb.pw.bi.getLinearVelocity(pb.body, tmpVel);
            pb.pvx = tmpVel.getX(); pb.pvy = tmpVel.getY(); pb.pvz = tmpVel.getZ();
        }

        for (PhysicsWorld pw : rt.worlds()) pw.step(c);

        // чтение результатов и рендер
        for (PhysBlock pb : new ArrayList<>(blocks)) {
            if (pb.body < 0 || pb.frozenBody || pb.parked || pb.waiting) continue;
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
            if (pb.frozenBody) continue; // ждёт коллизию мира — не тянем сквозь несобранную секцию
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
        if (d == null || !d.isValid()) { solidify(pb); return; } // картинку убили — блок не теряем
        if (pb.hitbox == null || !pb.hitbox.isValid()) {
            if (pb.hitbox != null) byEntity.remove(pb.hitbox.getUniqueId());
            try {
                pb.hitbox = spawnHitbox(pb.pw.world, pb.x, pb.y, pb.z);
                byEntity.put(pb.hitbox.getUniqueId(), pb);
            } catch (Throwable t) {
                pb.hitbox = null;
            }
        }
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
            Player src = pb.lastToucher != null && tick - pb.lastTouch < 200 ? Bukkit.getPlayer(pb.lastToucher) : null;
            for (Entity e : pb.pw.world.getNearbyEntities(new BoundingBox(pb.x - 0.9, pb.y - 0.9, pb.z - 0.9, pb.x + 0.9, pb.y + 0.9, pb.z + 0.9))) {
                if (!(e instanceof LivingEntity le) || e.getScoreboardTags().contains(TAG)) continue;
                if (le instanceof Player pl && (pl.getGameMode() == org.bukkit.GameMode.CREATIVE || pl.getGameMode() == org.bukkit.GameMode.SPECTATOR)) continue;
                if (le.getNoDamageTicks() > 0) continue;
                // свой удар/бросок с близкого расстояния не ранит самого игрока
                if (le.getUniqueId().equals(pb.lastToucher) && tick - pb.lastTouch < 10) continue;
                double dmg = Math.min(20.0, (sp - 8) * 0.35 * Math.sqrt(pb.mat.mass()));
                // источник урона с виновником — PvP/регион-плагины могут отменить
                var b = org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.FALLING_BLOCK)
                        .withDamageLocation(new Location(pb.pw.world, pb.x, pb.y, pb.z));
                if (src != null && src.isValid() && src != le) b.withCausingEntity(src).withDirectEntity(src);
                le.damage(dmg, b.build());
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
        // замороженные не трогаем: разморозит tick(), когда будет коллизия/игроки рядом
        if (pb.body >= 0 && !pb.frozenBody && !pb.parked && !pb.waiting) pb.pw.bi.activateBody(pb.body);
    }

    @SuppressWarnings("unused")
    private static EActivation act(boolean b) { return b ? EActivation.Activate : EActivation.DontActivate; }
}
