package dev.tearsmilk.alfheim.rope;

import com.github.stephengold.joltjni.Quat;
import com.github.stephengold.joltjni.RVec3;
import com.github.stephengold.joltjni.Vec3;
import dev.tearsmilk.alfheim.block.BlockManager;
import dev.tearsmilk.alfheim.block.PhysBlock;
import dev.tearsmilk.alfheim.physics.PhysicsModule;
import dev.tearsmilk.alfheim.physics.PhysicsRuntime;
import dev.tearsmilk.alfheim.physics.PhysicsWorld;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Верёвки и цепи. Модуль тика физики: в preStep — натяжение верёвок толкает тела Jolt
 * (импульс в точке крепления) и качает игроков; в postStep — решатель Верле и рендер.
 */
public final class RopeManager implements PhysicsModule {
    private final JavaPlugin plugin;
    private final PhysicsRuntime rt;
    private final BlockManager blocks;
    private final List<Rope> ropes = new ArrayList<>();
    private final Map<UUID, RopeCollider> colliders = new HashMap<>();
    private final Map<UUID, Pending> pending = new HashMap<>();
    private RopeSettings cfg;
    private FileConfiguration cfgSource;
    private int nextId;
    private long tick;

    private final RVec3 tmpPos = new RVec3();
    private final Quat tmpRot = new Quat();
    private final Vec3 tmpLin = new Vec3();
    private final Vec3 tmpAng = new Vec3();

    /** Первый конец, выбранный игроком. */
    static final class Pending {
        RopeEnd end;
        boolean chain;
        World world;
    }

    /** Мгновенное состояние конца для расчёта натяжения. */
    private static final class EndState {
        double px, py, pz;
        double vx, vy, vz;
        double rx, ry, rz;
        double invMass;
        boolean body;
        boolean active;
    }

    private final EndState ea = new EndState(), eb = new EndState();

    public RopeManager(JavaPlugin plugin, PhysicsRuntime rt, BlockManager blocks) {
        this.plugin = plugin;
        this.rt = rt;
        this.blocks = blocks;
        RopeItem.init(plugin);
        reloadIfNeeded();
        cleanupStray();
        // игрок на верёвке (качается/тащит её) «занят»: другие модули не реагируют на его клики
        blocks.addHoldCheck(p -> !selfCheck && attached(p) != null);
    }

    private boolean selfCheck;

    /** Игрок держит что-то в другом модуле (физблок, куклу, структуру) — верёвка на клик не реагирует. */
    boolean busyElsewhere(Player p) {
        selfCheck = true;
        try {
            return blocks.isBusy(p);
        } finally {
            selfCheck = false;
        }
    }

    RopeSettings cfg() { return cfg; }
    BlockManager blocks() { return blocks; }
    long tick() { return tick; }
    public int count() { return ropes.size(); }

    private void reloadIfNeeded() {
        FileConfiguration c = plugin.getConfig();
        if (c != cfgSource) {
            cfgSource = c;
            cfg = RopeSettings.load(c);
        }
    }

    private void cleanupStray() {
        for (World w : Bukkit.getWorlds()) {
            for (Entity e : w.getEntities()) if (e.getScoreboardTags().contains(RopeRenderer.TAG)) e.remove();
        }
    }

    // ------------------------------------------------------------------ создание / удаление

    Rope create(World w, boolean chain, RopeEnd a, RopeEnd b, double length) {
        if (ropes.size() >= cfg.max) return null;
        RopeSettings.Kind k = chain ? cfg.chain : cfg.rope;
        length = Math.max(1.0, Math.min(cfg.maxLength, length));
        int maxSegs = (int) Math.ceil(cfg.maxLength / 0.15);
        int shown = 0;
        for (Rope o : ropes) shown += o.m;
        int left = cfg.maxDisplays - shown;
        if (left < 2) return null;
        Rope r = new Rope(nextId++, w, chain, a, b, length, k.segment, Math.min(160, maxSegs),
                Math.min(cfg.renderSegments, left));
        RopeRenderer.spawn(r, k);
        ropes.add(r);
        return r;
    }

    void remove(Rope r) {
        RopeRenderer.remove(r);
        ropes.remove(r);
    }

    public void clear() {
        for (Rope r : new ArrayList<>(ropes)) remove(r);
        pending.clear();
    }

    List<Rope> ropes() { return ropes; }

    /** Мир выгружается: снять его верёвки, ожидающие концы и коллайдер (держит ссылку на World). */
    public void removeWorld(World w) {
        UUID id = w.getUID();
        for (Rope r : new ArrayList<>(ropes)) if (r.world.getUID().equals(id)) remove(r);
        pending.values().removeIf(pd -> pd.world.getUID().equals(id));
        colliders.remove(id);
    }

    Pending pending(Player p) { return pending.get(p.getUniqueId()); }

    void setPending(Player p, RopeEnd e, boolean chain) {
        Pending pd = new Pending();
        pd.end = e;
        pd.chain = chain;
        pd.world = p.getWorld();
        pending.put(p.getUniqueId(), pd);
    }

    Pending clearPending(Player p) { return pending.remove(p.getUniqueId()); }

    /** Верёвка, на которой висит/которую держит игрок, и сторона (0/1); null — нет. */
    Object[] attached(Player p) {
        for (Rope r : ropes) {
            for (int side = 0; side < 2; side++) {
                RopeEnd e = r.end(side);
                if (e.kind == RopeEnd.Kind.PLAYER && p.getUniqueId().equals(e.player)) return new Object[]{r, side};
            }
        }
        return null;
    }

    /** Верёвка ближе всего к лучу взгляда (в пределах допуска), иначе null. */
    Rope nearestOnRay(Player p, double tol) {
        Location eye = p.getEyeLocation();
        Vector d = eye.getDirection();
        Rope best = null;
        double bd = tol;
        for (Rope r : ropes) {
            if (!r.world.equals(p.getWorld())) continue;
            double dist = r.rayDistance(eye.getX(), eye.getY(), eye.getZ(), d.getX(), d.getY(), d.getZ(), cfg.reach);
            if (!Double.isNaN(dist) && dist < bd) { bd = dist; best = r; }
        }
        return best;
    }

    void releasePlayer(UUID id) {
        for (Rope r : ropes) {
            if (r.a.kind == RopeEnd.Kind.PLAYER && id.equals(r.a.player)) { r.a.free(); r.asleep = false; }
            if (r.b.kind == RopeEnd.Kind.PLAYER && id.equals(r.b.player)) { r.b.free(); r.asleep = false; }
        }
    }

    void removePlayer(UUID id) {
        pending.remove(id);
        releasePlayer(id);
    }

    /** Конец на физблоке: точка попадания луча → локальные координаты тела. */
    RopeEnd bodyEnd(PhysBlock pb, Vector hit) {
        float lx = 0, ly = 0.5f, lz = 0;
        if (hit != null && pb.alive()) {
            pb.physicsWorld().bi.getPositionAndRotation(pb.bodyId(), tmpPos, tmpRot);
            Quaternionf q = new Quaternionf(tmpRot.getX(), tmpRot.getY(), tmpRot.getZ(), tmpRot.getW()).conjugate();
            Vector3f loc = q.transform(new Vector3f((float) (hit.getX() - tmpPos.xx()), (float) (hit.getY() - tmpPos.yy()),
                    (float) (hit.getZ() - tmpPos.zz())));
            lx = clamp(loc.x); ly = clamp(loc.y); lz = clamp(loc.z);
        }
        RopeEnd e = RopeEnd.body(pb, lx, ly, lz);
        refreshBody(e);
        return e;
    }

    private static float clamp(float v) { return Math.max(-0.5f, Math.min(0.5f, v)); }

    // ------------------------------------------------------------------ тик

    @Override
    public void preStep(long t) {
        if (!rt.ready()) return;
        tick = t;
        reloadIfNeeded();
        Map<World, List<Player>> playersBy = new IdentityHashMap<>();
        for (Player p : Bukkit.getOnlinePlayers()) playersBy.computeIfAbsent(p.getWorld(), k -> new ArrayList<>()).add(p);
        double park = rt.cfg().parkDistance;
        if (t % 100 == 0) colliders.keySet().removeIf(id -> Bukkit.getWorld(id) == null);
        for (Rope r : new ArrayList<>(ropes)) {
            if (Bukkit.getWorld(r.world.getUID()) == null) { remove(r); continue; }
            // раз в секунду: точечные якоря — блок на месте? иначе конец свободен
            if ((t + r.id) % 20 == 0) { checkAnchor(r, r.a); checkAnchor(r, r.b); }
            refresh(r, r.a);
            refresh(r, r.b);
            if (!r.a.pinned() && !r.b.pinned()) { remove(r); continue; }
            r.parked = !near(r, playersBy.get(r.world), park);
            if (r.parked) continue;
            for (int side = 0; side < 2; side++) {
                RopeEnd e = r.end(side);
                if (e.kind != RopeEnd.Kind.PLAYER) continue;
                e.swing = r.end(1 - side).kind == RopeEnd.Kind.POINT;
                if (!e.swing) continue;
                Player p = Bukkit.getPlayer(e.player);
                if (p != null && RopeSwing.step(r, side, p, cfg, tick)) { e.free(); r.asleep = false; }
            }
            tension(r);
        }
    }

    @Override
    public void postStep(long t) {
        if (!rt.ready()) return;
        for (RopeCollider c : colliders.values()) c.beginTick();
        double g = rt.cfg().gravity;
        for (Rope r : new ArrayList<>(ropes)) {
            if (r.parked) continue;
            refresh(r, r.a);
            refresh(r, r.b);
            boolean endsMoved = Double.isNaN(r.lastAx)
                    || sq(r.a.x - r.lastAx, r.a.y - r.lastAy, r.a.z - r.lastAz) > 1e-8
                    || sq(r.b.x - r.lastBx, r.b.y - r.lastBy, r.b.z - r.lastBz) > 1e-8;
            r.lastAx = r.a.x; r.lastAy = r.a.y; r.lastAz = r.a.z;
            r.lastBx = r.b.x; r.lastBy = r.b.y; r.lastBz = r.b.z;
            if (endsMoved) { r.asleep = false; r.still = 0; }
            // спящая верёвка раз в 40 тиков проверяет, не убрали ли под ней блоки
            if (r.asleep && (t + r.id) % 40 != 0) continue;
            RopeCollider col = colliders.computeIfAbsent(r.world.getUID(), k -> new RopeCollider(r.world));
            double moved = r.step(cfg, g, col);
            if (moved < 2e-4) { if (++r.still > 30) r.asleep = true; }
            else { r.still = 0; r.asleep = false; }
            if (r.a.pinned() && r.b.pinned() && r.path - r.length() > cfg.breakStretch + r.length() * 0.25) {
                snap(r);
                continue;
            }
            RopeRenderer.update(r, r.chain ? cfg.chain : cfg.rope);
        }
    }

    @Override
    public void shutdown() {
        for (Rope r : ropes) RopeRenderer.remove(r);
        ropes.clear();
        pending.clear();
        colliders.clear();
    }

    private void snap(Rope r) {
        double mx = r.x[r.n / 2], my = r.y[r.n / 2], mz = r.z[r.n / 2];
        r.world.playSound(new Location(r.world, mx, my, mz), r.chain ? Sound.BLOCK_CHAIN_BREAK : Sound.ITEM_LEAD_BREAK,
                SoundCategory.BLOCKS, 1f, 0.9f);
        remove(r);
    }

    /**
     * Как у физблоков: parkDistance &lt;= 0 — не парковать никогда; иначе «рядом», если игрок в park от любого
     * конца или в park + L/2 от середины. Пока на конце висит активный (не запаркованный) физблок —
     * не парковать, иначе он сорвётся с верёвки.
     */
    private static boolean near(Rope r, List<Player> ps, double park) {
        if (park <= 0) return true;
        for (int side = 0; side < 2; side++) {
            RopeEnd e = r.end(side);
            if (e.kind == RopeEnd.Kind.BODY && e.block != null && e.block.alive() && !e.block.frozen()) return true;
        }
        if (ps == null) return false;
        double cx = r.x[r.n / 2], cz = r.z[r.n / 2];
        double park2 = park * park;
        double mid = park + r.length() / 2;
        double mid2 = mid * mid;
        for (Player p : ps) {
            double px = p.getX(), pz = p.getZ();
            if (sq(px - cx, 0, pz - cz) <= mid2) return true;
            if (sq(px - r.a.x, 0, pz - r.a.z) <= park2 || sq(px - r.b.x, 0, pz - r.b.z) <= park2) return true;
        }
        return false;
    }

    /** Точечный конец: блок-якорь сломан/стал физблоком/взорван (пустая коллизия) — конец свободен. */
    private void checkAnchor(Rope r, RopeEnd e) {
        if (e.kind != RopeEnd.Kind.POINT || !e.anchored) return;
        if (!r.world.isChunkLoaded(e.bx >> 4, e.bz >> 4)) return;
        org.bukkit.block.Block b = r.world.getBlockAt(e.bx, e.by, e.bz);
        if (!hasAnchor(b, e.needSolid)) {
            e.free();
            r.asleep = false;
            r.still = 0;
        }
    }

    /** Держит ли блок якорь: needSolid — есть коллизия, иначе — просто не воздух. */
    static boolean hasAnchor(org.bukkit.block.Block b, boolean needSolid) {
        if (b.getType().isAir()) return false;
        if (!needSolid) return true;
        try {
            return !b.getCollisionShape().getBoundingBoxes().isEmpty();
        } catch (Throwable ex) {
            return b.getType().isSolid();
        }
    }

    /** Обновить положение конца; невалидный конец становится свободным. */
    private void refresh(Rope r, RopeEnd e) {
        switch (e.kind) {
            case PLAYER -> {
                Player p = Bukkit.getPlayer(e.player);
                if (p == null || !p.isOnline() || p.isDead() || !p.getWorld().equals(r.world)) {
                    e.free();
                    r.asleep = false;
                    return;
                }
                Location l = p.getLocation();
                double nx, ny, nz;
                if (e.swing) {
                    nx = l.getX(); ny = l.getY() + RopeSwing.GRIP; nz = l.getZ();
                } else {
                    // правая рука: чуть вправо, вперёд и ниже глаз
                    Location eye = p.getEyeLocation();
                    double yaw = Math.toRadians(eye.getYaw());
                    double fx = -Math.sin(yaw), fz = Math.cos(yaw);
                    nx = eye.getX() + fx * 0.3 - fz * 0.38;
                    ny = eye.getY() - 0.55;
                    nz = eye.getZ() + fz * 0.3 + fx * 0.38;
                }
                if (e.hasPrev) {
                    e.vx = (nx - e.x) * 20; e.vy = (ny - e.y) * 20; e.vz = (nz - e.z) * 20;
                    if (sq(e.vx, e.vy, e.vz) > 3600) { e.vx = e.vy = e.vz = 0; }
                }
                if (!e.swing) e.hasPrev = true;
                e.x = nx; e.y = ny; e.z = nz;
            }
            case BODY -> {
                PhysBlock pb = e.block;
                if (pb == null || !pb.alive() || !pb.world().equals(r.world)) {
                    e.free();
                    r.asleep = false;
                    return;
                }
                refreshBody(e);
            }
            default -> { }
        }
    }

    /** Обновить положение конца на физблоке (для ожидающего конца перед натяжением). */
    void refreshEnd(RopeEnd e) {
        if (e.kind == RopeEnd.Kind.BODY && e.block != null && e.block.alive()) refreshBody(e);
    }

    private void refreshBody(RopeEnd e) {
        PhysBlock pb = e.block;
        pb.physicsWorld().bi.getPositionAndRotation(pb.bodyId(), tmpPos, tmpRot);
        Vector3f off = new Quaternionf(tmpRot.getX(), tmpRot.getY(), tmpRot.getZ(), tmpRot.getW())
                .transform(new Vector3f(e.lx, e.ly, e.lz));
        e.x = tmpPos.xx() + off.x;
        e.y = tmpPos.yy() + off.y;
        e.z = tmpPos.zz() + off.z;
    }

    // ------------------------------------------------------------------ натяжение → Jolt

    /**
     * Ограничение «не длиннее верёвки» между концами: C = растяжение &gt; 0 ⇒ импульс λ·n в точке крепления
     * (n — вдоль верёвки к соседнему узлу), λ из эффективной массы тела в этой точке (куб: I = m/6).
     */
    private void tension(Rope r) {
        RopeEnd a = r.a, b = r.b;
        if (!a.pinned() || !b.pinned()) return;
        if (a.kind != RopeEnd.Kind.BODY && b.kind != RopeEnd.Kind.BODY) return;
        if (a.kind == RopeEnd.Kind.BODY && b.kind == RopeEnd.Kind.BODY && a.block == b.block) return;
        if (!state(a, ea) || !state(b, eb)) return;
        if (!ea.active && !eb.active) return;
        double err;
        double[] na, nb;
        if (!r.wrapped()) {
            // прямая верёвка: ограничение расстояния между концами
            double dx = eb.px - ea.px, dy = eb.py - ea.py, dz = eb.pz - ea.pz;
            double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (d < 1e-6) return;
            err = d - r.length();
            na = new double[]{dx / d, dy / d, dz / d};
            nb = new double[]{-na[0], -na[1], -na[2]};
        } else {
            // огибает блоки: концы тянутся к своим опорам (первым узлам в контакте)
            err = r.tension(0, ea.px, ea.py, ea.pz) + r.tension(1, eb.px, eb.py, eb.pz) - r.path + r.length();
            na = dir(r, r.pivotA, ea);
            nb = dir(r, r.pivotB, eb);
            if (na == null || nb == null) return;
        }
        err -= cfg.tautSlop;
        if (err <= 0) return;
        double wa = weight(ea, na), wb = weight(eb, nb);
        double w = wa + wb;
        if (w < 1e-9) return;
        double cdot = ea.vx * na[0] + ea.vy * na[1] + ea.vz * na[2] + eb.vx * nb[0] + eb.vy * nb[1] + eb.vz * nb[2];
        double bias = Math.min(cfg.maxCorrection, cfg.stiffness * err / PhysicsWorld.DT);
        if (cdot >= bias) return;
        double lambda = (bias - cdot) / w;
        if (ea.body && ea.active) impulse(a.block, na, lambda, ea);
        if (eb.body && eb.active) impulse(b.block, nb, lambda, eb);
    }

    private boolean state(RopeEnd e, EndState s) {
        s.px = e.x; s.py = e.y; s.pz = e.z;
        s.vx = s.vy = s.vz = 0;
        s.rx = s.ry = s.rz = 0;
        s.invMass = 0;
        s.body = false;
        s.active = false;
        switch (e.kind) {
            case PLAYER -> { s.vx = e.vx; s.vy = e.vy; s.vz = e.vz; }
            case BODY -> {
                PhysBlock pb = e.block;
                if (pb == null || !pb.alive()) return false;
                s.body = true;
                if (pb.frozen()) return true;
                s.active = true;
                var bi = pb.physicsWorld().bi;
                bi.getPositionAndRotation(pb.bodyId(), tmpPos, tmpRot);
                bi.getLinearAndAngularVelocity(pb.bodyId(), tmpLin, tmpAng);
                s.rx = e.x - tmpPos.xx(); s.ry = e.y - tmpPos.yy(); s.rz = e.z - tmpPos.zz();
                double wx = tmpAng.getX(), wy = tmpAng.getY(), wz = tmpAng.getZ();
                // скорость точки = v + ω × r, плюс гравитация за предстоящий шаг
                s.vx = tmpLin.getX() + (wy * s.rz - wz * s.ry);
                s.vy = tmpLin.getY() + (wz * s.rx - wx * s.rz) - rt.cfg().gravity * PhysicsWorld.DT;
                s.vz = tmpLin.getZ() + (wx * s.ry - wy * s.rx);
                s.invMass = 1.0 / Math.max(0.05, pb.mass());
            }
            default -> { }
        }
        return true;
    }

    private static double[] dir(Rope r, int nb, EndState s) {
        double dx = r.x[nb] - s.px, dy = r.y[nb] - s.py, dz = r.z[nb] - s.pz;
        double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (d < 1e-6) return null;
        return new double[]{dx / d, dy / d, dz / d};
    }

    /** 1/m_eff = 1/m + (r×n)·I⁻¹(r×n), для единичного куба I⁻¹ = 6/m. */
    private static double weight(EndState s, double[] n) {
        if (!s.body || !s.active) return 0;
        double cx = s.ry * n[2] - s.rz * n[1], cy = s.rz * n[0] - s.rx * n[2], cz = s.rx * n[1] - s.ry * n[0];
        return s.invMass + 6.0 * s.invMass * (cx * cx + cy * cy + cz * cz);
    }

    private static void impulse(PhysBlock pb, double[] n, double lambda, EndState s) {
        pb.physicsWorld().bi.addImpulse(pb.bodyId(), (float) (n[0] * lambda), (float) (n[1] * lambda), (float) (n[2] * lambda),
                s.px, s.py, s.pz);
    }

    private static double sq(double a, double b, double c) { return a * a + b * b + c * c; }

    // ------------------------------------------------------------------ команды

    private static void msg(CommandSender s, String text) {
        s.sendRichMessage("<gradient:#c7a6ff:#7fd8ff>Alfheim</gradient> <dark_gray>»</dark_gray> <gray>" + text);
    }

    /** /alf rope | /alf chain | /alf ropes [clear]. */
    public void command(CommandSender s, String sub, String[] a) {
        switch (sub) {
            case "rope", "chain" -> {
                if (!(s instanceof Player p)) { msg(s, "только игрок"); return; }
                boolean chain = sub.equals("chain");
                p.getInventory().addItem(RopeItem.create(chain));
                msg(s, chain ? "держи цепь" : "держи верёвку");
            }
            case "ropes" -> {
                String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
                if (op.equals("clear")) {
                    int n = ropes.size();
                    clear();
                    msg(s, "верёвок снято: <white>" + n);
                } else {
                    int sleeping = 0;
                    for (Rope r : ropes) if (r.asleep || r.parked) sleeping++;
                    msg(s, "верёвок: <white>" + ropes.size() + "</white> (спят " + sleeping + "), макс. " + cfg.max
                            + " — /alf ropes clear");
                }
            }
            default -> { }
        }
    }

    public List<String> tab(String[] a) {
        if (a.length == 2 && a[0].equalsIgnoreCase("ropes")) return List.of("clear");
        return List.of();
    }
}
