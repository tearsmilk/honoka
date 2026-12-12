package dev.tearsmilk.alfheim.structure;

import com.github.stephengold.joltjni.BoxShapeSettings;
import com.github.stephengold.joltjni.MassProperties;
import com.github.stephengold.joltjni.Quat;
import com.github.stephengold.joltjni.RVec3;
import com.github.stephengold.joltjni.ShapeRefC;
import com.github.stephengold.joltjni.ShapeResult;
import com.github.stephengold.joltjni.StaticCompoundShapeSettings;
import com.github.stephengold.joltjni.Vec3;
import com.github.stephengold.joltjni.enumerate.EActivation;
import dev.tearsmilk.alfheim.Settings;
import dev.tearsmilk.alfheim.block.BlockManager;
import dev.tearsmilk.alfheim.block.PhysMaterial;
import dev.tearsmilk.alfheim.physics.PhysicsModule;
import dev.tearsmilk.alfheim.physics.PhysicsRuntime;
import dev.tearsmilk.alfheim.physics.PhysicsWorld;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Axis;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.TileState;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Orientable;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.block.structure.StructureRotation;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Многоблочные жёсткие структуры: валка деревьев, /alf lift, захват, удары, возврат в мир. */
public final class StructureManager implements PhysicsModule {
    /** Маркер «полный куб» для {@link RigidStructure.Part#boxes}. */
    static final float[] FULL = {0f, 0f, 0f, 1f, 1f, 1f};
    public static final String TAG = "alfheim_struct";
    private static final Vector3f ONE = new Vector3f(1f, 1f, 1f);
    private static final int ALL_HITBOXES_UP_TO = 200;

    private final JavaPlugin plugin;
    private final PhysicsRuntime rt;
    private final BlockManager bm;
    private final List<RigidStructure> list = new ArrayList<>();
    private final Map<UUID, RigidStructure> byEntity = new HashMap<>();
    private final Map<UUID, Hold> holds = new HashMap<>();
    private FileConfiguration cfgSrc;
    private StructureConfig cfg;
    private int nextId;
    private long tick;
    /** Идёт проверка прав через BlockBreakEvent — своё же событие не должно снова валить дерево. */
    private boolean checkingBreaks;
    private static final BlockFace[] FACES = {BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH,
            BlockFace.EAST, BlockFace.WEST};
    /** Дисплеи переставляются, когда ЦМ ушёл от якоря дальше этого (или в другой чанк). */
    private static final double REANCHOR = 8.0;

    private final Quat tmpRot = new Quat();
    private final Vec3 tmpVel = new Vec3();

    static final class Hold {
        RigidStructure s;
        double distance;
        long since;
    }

    public StructureManager(JavaPlugin plugin, PhysicsRuntime rt, BlockManager bm) {
        this.plugin = plugin;
        this.rt = rt;
        this.bm = bm;
        bm.addHoldCheck(this::isHolding);
    }

    /** Конфиг перечитывается сам после /alf reload (getConfig() отдаёт новый объект). */
    StructureConfig cfg() {
        FileConfiguration c = plugin.getConfig();
        if (c != cfgSrc || cfg == null) {
            cfgSrc = c;
            cfg = StructureConfig.load(c);
        }
        return cfg;
    }

    public int count() { return list.size(); }
    public List<RigidStructure> structures() { return list; }

    public int blockCount() {
        int n = 0;
        for (RigidStructure s : list) n += s.parts.size();
        return n;
    }

    public RigidStructure byEntity(Entity e) { return e == null ? null : byEntity.get(e.getUniqueId()); }

    // ================================================================== создание

    /**
     * Превратить набор блоков мира в одну жёсткую структуру. Блоки становятся воздухом без дропа.
     * Скорости — блоки/с и рад/с. null — не получилось (лимиты, нет коллизии и т.п.).
     */
    public RigidStructure create(World w, Collection<Block> blocks, RigidStructure.Kind kind, Vector vel, Vector spin) {
        StructureConfig c = cfg();
        if (!rt.ready() || !c.enabled || list.size() >= c.max || blocks.size() < 2) return null;
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (Block b : blocks) {
            minX = Math.min(minX, b.getX()); minY = Math.min(minY, b.getY()); minZ = Math.min(minZ, b.getZ());
            maxX = Math.max(maxX, b.getX()); maxY = Math.max(maxY, b.getY()); maxZ = Math.max(maxZ, b.getZ());
        }
        List<RigidStructure.Part> parts = new ArrayList<>(blocks.size());
        for (Block b : blocks) {
            BlockData data = b.getBlockData().clone();
            Material m = data.getMaterial();
            if (m.isAir()) continue;
            parts.add(new RigidStructure.Part(data, b.getX() - minX, b.getY() - minY, b.getZ() - minZ,
                    PhysMaterial.of(m).mass(), boxesOf(data, b.getLocation()), Tag.LOGS.isTagged(m), Tag.LEAVES.isTagged(m)));
        }
        if (parts.size() < 2) return null;
        PhysicsWorld pw = rt.world(w);
        if (pw == null || !pw.hasRoom()) return null;
        RigidStructure s = new RigidStructure(nextId++, pw, kind, parts);
        if (!buildBody(s, minX, minY, minZ, vel, spin)) return null;
        Set<Long> taken = new HashSet<>(blocks.size() * 2);
        for (Block b : blocks) taken.add(wkey(b.getX(), b.getY(), b.getZ()));
        for (Block b : blocks) b.setType(Material.AIR, false);
        dropDetached(w, blocks, taken);
        pw.collision.markDirtyBox(minX - 1, minY - 1, minZ - 1, maxX + 1, maxY + 1, maxZ + 1);
        spawnEntities(s);
        list.add(s);
        return s;
    }

    /**
     * Соседи поднятых блоков, потерявшие опору (факелы, лестницы, лианы, какао, таблички, вторая половина двери…),
     * ломаются как при обычном разрушении — с дропом и обновлением физики дальше по цепочке.
     */
    private static void dropDetached(World w, Collection<Block> blocks, Set<Long> taken) {
        Set<Long> checked = new HashSet<>();
        for (Block b : blocks) {
            for (BlockFace f : FACES) {
                int x = b.getX() + f.getModX(), y = b.getY() + f.getModY(), z = b.getZ() + f.getModZ();
                if (y < w.getMinHeight() || y >= w.getMaxHeight() || !w.isChunkLoaded(x >> 4, z >> 4)) continue;
                long k = wkey(x, y, z);
                if (taken.contains(k) || !checked.add(k)) continue;
                Block n = w.getBlockAt(x, y, z);
                if (n.getType().isAir()) continue;
                try {
                    if (!n.getBlockData().isSupported(n)) n.breakNaturally();
                } catch (Throwable ignored) { }
            }
        }
    }

    private static float[] boxesOf(BlockData data, Location at) {
        try {
            Collection<BoundingBox> bbs = data.getCollisionShape(at).getBoundingBoxes();
            if (bbs.isEmpty()) return null;
            float[] out = new float[bbs.size() * 6];
            int i = 0;
            for (BoundingBox b : bbs) {
                out[i++] = (float) b.getMinX(); out[i++] = (float) b.getMinY(); out[i++] = (float) b.getMinZ();
                out[i++] = (float) b.getMaxX(); out[i++] = (float) b.getMaxY(); out[i++] = (float) b.getMaxZ();
            }
            if (out.length == 6 && near(out[0], 0) && near(out[1], 0) && near(out[2], 0)
                    && near(out[3], 1) && near(out[4], 1) && near(out[5], 1)) return FULL;
            return out;
        } catch (Throwable t) {
            return data.isOccluding() ? FULL : null;
        }
    }

    private static boolean near(float v, float w) { return Math.abs(v - w) < 1e-4f; }

    /**
     * Составная форма: полные кубы сливаются жадно, прочие блоки — их коллизионными боксами.
     * Плотность каждой под-формы = масса блока / объём, поэтому масса тела = сумма масс блоков,
     * а центр масс Jolt считает взвешенно по массе.
     */
    private ShapeRefC buildShape(List<RigidStructure.Part> parts) {
        Map<Long, Float> cells = new HashMap<>();
        List<float[]> boxes = new ArrayList<>(); // cx,cy,cz,hx,hy,hz,density
        for (RigidStructure.Part p : parts) {
            if (p.detached || p.boxes == null) continue;
            if (p.boxes == FULL) {
                cells.put(BoxMerger.pack(p.lx, p.ly, p.lz), p.mass);
                continue;
            }
            float vol = 0f;
            for (int i = 0; i < p.boxes.length; i += 6) {
                vol += Math.max(0f, p.boxes[i + 3] - p.boxes[i]) * Math.max(0f, p.boxes[i + 4] - p.boxes[i + 1])
                        * Math.max(0f, p.boxes[i + 5] - p.boxes[i + 2]);
            }
            float density = p.mass / Math.max(0.02f, vol);
            for (int i = 0; i < p.boxes.length; i += 6) {
                boxes.add(new float[]{
                        p.lx + (p.boxes[i] + p.boxes[i + 3]) * 0.5f,
                        p.ly + (p.boxes[i + 1] + p.boxes[i + 4]) * 0.5f,
                        p.lz + (p.boxes[i + 2] + p.boxes[i + 5]) * 0.5f,
                        Math.max(0.01f, (p.boxes[i + 3] - p.boxes[i]) * 0.5f),
                        Math.max(0.01f, (p.boxes[i + 4] - p.boxes[i + 1]) * 0.5f),
                        Math.max(0.01f, (p.boxes[i + 5] - p.boxes[i + 2]) * 0.5f),
                        density});
            }
        }
        for (BoxMerger.Box b : BoxMerger.merge(cells)) {
            boxes.add(new float[]{b.x() + b.sx() * 0.5f, b.y() + b.sy() * 0.5f, b.z() + b.sz() * 0.5f,
                    b.sx() * 0.5f, b.sy() * 0.5f, b.sz() * 0.5f, b.density()});
        }
        if (boxes.isEmpty()) return null;
        if (boxes.size() == 1) {
            // StaticCompoundShape хочет >= 2 под-форм: режем единственный бокс пополам по длинной оси
            float[] b = boxes.remove(0);
            int ax = b[3] >= b[4] && b[3] >= b[5] ? 0 : (b[4] >= b[5] ? 1 : 2);
            float h = b[3 + ax] * 0.5f;
            float[] a1 = b.clone(), a2 = b.clone();
            a1[3 + ax] = h; a2[3 + ax] = h;
            a1[ax] -= h; a2[ax] += h;
            boxes.add(a1);
            boxes.add(a2);
        }
        StaticCompoundShapeSettings cs = new StaticCompoundShapeSettings();
        List<BoxShapeSettings> subs = new ArrayList<>(boxes.size());
        try {
            for (float[] b : boxes) {
                float minHalf = Math.min(b[3], Math.min(b[4], b[5]));
                BoxShapeSettings bs = new BoxShapeSettings(b[3], b[4], b[5], Math.min(0.05f, minHalf * 0.9f));
                bs.setDensity(Math.max(0.01f, b[6]));
                subs.add(bs);
                cs.addShape(b[0], b[1], b[2], bs);
            }
            try (ShapeResult res = cs.create()) {
                if (res.hasError()) {
                    plugin.getLogger().warning("[structures] форма не создана: " + res.getError());
                    return null;
                }
                return res.get();
            }
        } catch (Throwable t) {
            plugin.getLogger().warning("[structures] форма не создана: " + t);
            return null;
        } finally {
            cs.close();
            for (BoxShapeSettings bs : subs) bs.close();
        }
    }

    private boolean buildBody(RigidStructure s, int ox, int oy, int oz, Vector vel, Vector spin) {
        ShapeRefC shape = buildShape(s.parts);
        if (shape == null) return false;
        applyShapeInfo(s, shape);
        float fr = 0f, re = 0f, m = 0f;
        for (RigidStructure.Part p : s.parts) {
            if (p.boxes == null) continue;
            PhysMaterial pm = PhysMaterial.of(p.data.getMaterial());
            fr += pm.friction() * p.mass;
            re += pm.restitution() * p.mass;
            m += p.mass;
        }
        PhysicsWorld.BodySpec spec = new PhysicsWorld.BodySpec();
        spec.shape = shape;
        spec.x = ox; spec.y = oy; spec.z = oz;
        spec.massFromShape = true;
        spec.mass = s.mass;
        spec.pushable = false;
        spec.friction = m > 0 ? fr / m : 0.6f;
        spec.restitution = m > 0 ? Math.min(0.3f, re / m) : 0.05f;
        if (vel != null) { spec.vx = (float) vel.getX(); spec.vy = (float) vel.getY(); spec.vz = (float) vel.getZ(); }
        if (spin != null) { spec.wx = (float) spin.getX(); spec.wy = (float) spin.getY(); spec.wz = (float) spin.getZ(); }
        s.body = s.pw.createBody(spec, rt.cfg());
        if (s.body < 0) {
            shape.close();
            s.shape = null;
            return false;
        }
        s.launch = new float[]{spec.vx, spec.vy, spec.vz, spec.wx, spec.wy, spec.wz};
        s.x = ox + s.comX; s.y = oy + s.comY; s.z = oz + s.comZ;
        s.rot.identity();
        s.born = tick;
        return true;
    }

    /** Центр масс, масса, радиус из готовой формы. */
    private void applyShapeInfo(RigidStructure s, ShapeRefC shape) {
        s.shape = shape;
        Vec3 com = shape.getCenterOfMass();
        s.comX = com.getX(); s.comY = com.getY(); s.comZ = com.getZ();
        try (MassProperties mp = shape.getMassProperties()) {
            s.mass = mp.getMass();
        }
        float r = 0f;
        for (RigidStructure.Part p : s.parts) {
            float dx = p.lx + 0.5f - s.comX, dy = p.ly + 0.5f - s.comY, dz = p.lz + 0.5f - s.comZ;
            r = Math.max(r, (float) Math.sqrt(dx * dx + dy * dy + dz * dz) + 0.87f);
        }
        s.radius = r;
    }

    private void spawnEntities(RigidStructure s) {
        s.ax = s.x; s.ay = s.y; s.az = s.z;
        Quaternionf q = new Quaternionf(s.rot);
        for (RigidStructure.Part p : s.parts) spawnDisplay(s, p, q);
        for (RigidStructure.Part p : pickHitboxParts(s)) {
            p.wantsHitbox = true;
            spawnHitbox(s, p);
        }
    }

    /** Смещение дисплея от якоря: rot * (угол блока − ЦМ) + (ЦМ − якорь). */
    private static Vector3f translation(RigidStructure s, RigidStructure.Part p, Quaternionf q) {
        Vector3f tr = q.transform(new Vector3f(p.lx - s.comX, p.ly - s.comY, p.lz - s.comZ));
        return tr.add((float) (s.x - s.ax), (float) (s.y - s.ay), (float) (s.z - s.az));
    }

    private void spawnDisplay(RigidStructure s, RigidStructure.Part p, Quaternionf q) {
        World w = s.pw.world;
        Transformation t = new Transformation(translation(s, p, q), new Quaternionf(q), ONE, new Quaternionf());
        p.display = w.spawn(new Location(w, s.ax, s.ay, s.az), BlockDisplay.class, d -> {
            d.setBlock(p.data);
            d.setPersistent(false);
            d.addScoreboardTag(BlockManager.TAG);
            d.addScoreboardTag(TAG);
            d.setTeleportDuration(1);
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(1);
            d.setTransformation(t);
        });
        byEntity.put(p.display.getUniqueId(), s);
    }

    private void spawnHitbox(RigidStructure s, RigidStructure.Part p) {
        World w = s.pw.world;
        Vector3f off = s.offset(p, new Vector3f());
        double x = s.x + off.x, y = s.y + off.y - 0.5, z = s.z + off.z;
        p.hitbox = w.spawn(new Location(w, x, y, z), Interaction.class, i -> {
            i.setInteractionWidth(1.0f);
            i.setInteractionHeight(1.0f);
            i.setResponsive(true);
            i.setPersistent(false);
            i.addScoreboardTag(BlockManager.TAG);
            i.addScoreboardTag(TAG);
        });
        p.hx = x; p.hy = y; p.hz = z;
        byEntity.put(p.hitbox.getUniqueId(), s);
    }

    /** Пропавшие дисплеи/хитбоксы (выгрузка сущностей, /kill) пересоздаются, устаревшие UUID убираются. */
    private void ensureEntities(RigidStructure s) {
        World w = s.pw.world;
        Quaternionf q = null;
        Vector3f off = new Vector3f();
        boolean anchorLoaded = w.isChunkLoaded((int) Math.floor(s.ax) >> 4, (int) Math.floor(s.az) >> 4);
        for (RigidStructure.Part p : s.parts) {
            if (p.detached) continue;
            if (p.display == null || !p.display.isValid()) {
                if (p.display != null) { byEntity.remove(p.display.getUniqueId()); p.display = null; }
                if (anchorLoaded) {
                    if (q == null) q = new Quaternionf(s.rot);
                    spawnDisplay(s, p, q);
                }
            }
            if (p.wantsHitbox && (p.hitbox == null || !p.hitbox.isValid())) {
                if (p.hitbox != null) { byEntity.remove(p.hitbox.getUniqueId()); p.hitbox = null; }
                s.offset(p, off);
                if (w.isChunkLoaded((int) Math.floor(s.x + off.x) >> 4, (int) Math.floor(s.z + off.z) >> 4)) spawnHitbox(s, p);
            }
        }
    }

    /** До ~200 блоков — хитбокс на каждый, иначе только на поверхностные (и не больше max-hitboxes). */
    private List<RigidStructure.Part> pickHitboxParts(RigidStructure s) {
        int cap = cfg().maxHitboxes;
        List<RigidStructure.Part> out;
        if (s.parts.size() <= Math.min(ALL_HITBOXES_UP_TO, cap)) {
            out = s.parts;
        } else {
            Set<Long> occ = new HashSet<>();
            for (RigidStructure.Part p : s.parts) occ.add(BoxMerger.pack(p.lx + 1, p.ly + 1, p.lz + 1));
            out = new ArrayList<>();
            for (RigidStructure.Part p : s.parts) {
                int x = p.lx + 1, y = p.ly + 1, z = p.lz + 1;
                if (!occ.contains(BoxMerger.pack(x + 1, y, z)) || !occ.contains(BoxMerger.pack(x - 1, y, z))
                        || !occ.contains(BoxMerger.pack(x, y + 1, z)) || !occ.contains(BoxMerger.pack(x, y - 1, z))
                        || !occ.contains(BoxMerger.pack(x, y, z + 1)) || !occ.contains(BoxMerger.pack(x, y, z - 1))) {
                    out.add(p);
                }
            }
        }
        if (out.size() > cap) {
            List<RigidStructure.Part> thin = new ArrayList<>(cap);
            double step = out.size() / (double) cap;
            for (int i = 0; i < cap; i++) thin.add(out.get((int) (i * step)));
            out = thin;
        }
        return out;
    }

    // ================================================================== валка деревьев

    private static final int[][] N6 = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
    private static final int[][] N26;
    static {
        N26 = new int[26][];
        int i = 0;
        for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
            if (dx != 0 || dy != 0 || dz != 0) N26[i++] = new int[]{dx, dy, dz};
        }
    }

    private static long wkey(int x, int y, int z) {
        return ((long) x & 0x3ffffff) << 38 | ((long) z & 0x3ffffff) << 12 | (y & 0xfff);
    }

    /**
     * Игрок сломал бревно (блок ещё стоит — событие MONITOR). Каждая компонента связных брёвен вокруг,
     * не опирающаяся на землю, вместе со своей листвой валится одной структурой в сторону взгляда.
     */
    public void onLogBroken(Player p, Block broken) {
        StructureConfig c = cfg();
        if (checkingBreaks || !c.enabled || !c.treeFelling || !rt.ready() || p.getGameMode() != GameMode.SURVIVAL) return;
        if (!Tag.LOGS.isTagged(broken.getType())) return;
        World w = broken.getWorld();
        Set<Long> seen = new HashSet<>();
        long brokenKey = wkey(broken.getX(), broken.getY(), broken.getZ());
        seen.add(brokenKey);
        Vector dir = p.getLocation().getDirection().setY(0);
        if (dir.lengthSquared() < 1e-4) dir = new Vector(1, 0, 0);
        dir.normalize();
        for (int[] d : N26) {
            Block start = broken.getRelative(d[0], d[1], d[2]);
            if (!Tag.LOGS.isTagged(start.getType()) || seen.contains(wkey(start.getX(), start.getY(), start.getZ()))) continue;
            List<Block> logs = floodLogs(start, seen, c.treeMaxBlocks);
            if (logs == null || grounded(logs, brokenKey)) continue;
            if (list.size() >= c.max) return;
            List<Block> all = new ArrayList<>(logs);
            gatherLeaves(logs, seen, all, c.treeMaxBlocks);
            all = breakable(p, all);
            if (all.size() < 2) continue;
            Vector spin = new Vector(dir.getZ(), 0, -dir.getX()).multiply(c.treeTipSpeed);
            Vector vel = dir.clone().multiply(0.4);
            create(w, all, RigidStructure.Kind.TREE, vel, spin);
        }
    }

    /** Брёвна по 26-соседству. null — компонента больше лимита (дом из брёвен и т.п.). */
    private static List<Block> floodLogs(Block start, Set<Long> seen, int cap) {
        List<Block> out = new ArrayList<>();
        ArrayDeque<Block> q = new ArrayDeque<>();
        q.add(start);
        seen.add(wkey(start.getX(), start.getY(), start.getZ()));
        World w = start.getWorld();
        while (!q.isEmpty()) {
            Block b = q.poll();
            out.add(b);
            if (out.size() > cap) return null;
            for (int[] d : N26) {
                int x = b.getX() + d[0], y = b.getY() + d[1], z = b.getZ() + d[2];
                if (y < w.getMinHeight() || y >= w.getMaxHeight() || !w.isChunkLoaded(x >> 4, z >> 4)) continue;
                long k = wkey(x, y, z);
                if (seen.contains(k)) continue;
                Block n = w.getBlockAt(x, y, z);
                if (!Tag.LOGS.isTagged(n.getType())) continue;
                seen.add(k);
                q.add(n);
            }
        }
        return out;
    }

    /**
     * Опора: рядом с каким-то бревном (любой из 26 соседей — снизу, сбоку, сверху) твёрдый блок не из этой
     * компоненты, не листва и не сломанный блок. Балкон/люстра из брёвен на камне так не падают.
     */
    private static boolean grounded(List<Block> logs, long brokenKey) {
        Set<Long> mine = new HashSet<>();
        for (Block b : logs) mine.add(wkey(b.getX(), b.getY(), b.getZ()));
        World w = logs.get(0).getWorld();
        for (Block b : logs) {
            for (int[] d : N26) {
                int x = b.getX() + d[0], y = b.getY() + d[1], z = b.getZ() + d[2];
                if (y < w.getMinHeight() || y >= w.getMaxHeight()) continue;
                // незагруженный сосед — опоры не видно, считаем опорой (не валим вслепую)
                if (!w.isChunkLoaded(x >> 4, z >> 4)) return true;
                long k = wkey(x, y, z);
                if (k == brokenKey || mine.contains(k)) continue;
                Material m = w.getBlockAt(x, y, z).getType();
                if (m.isSolid() && !Tag.LEAVES.isTagged(m)) return true;
            }
        }
        return false;
    }

    /**
     * Права на каждый блок: отменяемый BlockBreakEvent от имени игрока (приваты, логгеры видят каждый блок).
     * Блоки, где событие отменено, остаются в мире.
     */
    private List<Block> breakable(Player p, List<Block> blocks) {
        List<Block> out = new ArrayList<>(blocks.size());
        checkingBreaks = true;
        try {
            for (Block b : blocks) {
                BlockBreakEvent ev = new BlockBreakEvent(b, p);
                ev.setDropItems(false);
                ev.setExpToDrop(0);
                Bukkit.getPluginManager().callEvent(ev);
                if (!ev.isCancelled()) out.add(b);
            }
        } finally {
            checkingBreaks = false;
        }
        return out;
    }

    /** Листва: от брёвен по 6-соседству и дальше по листве с ростом distance (уходим от ствола). */
    private static void gatherLeaves(List<Block> logs, Set<Long> seen, List<Block> out, int cap) {
        ArrayDeque<Block> q = new ArrayDeque<>();
        World w = logs.get(0).getWorld();
        for (Block b : logs) {
            for (int[] d : N6) {
                if (out.size() >= cap) return;
                Block n = b.getRelative(d[0], d[1], d[2]);
                if (!naturalLeaf(n)) continue;
                long k = wkey(n.getX(), n.getY(), n.getZ());
                if (!seen.add(k)) continue;
                out.add(n);
                q.add(n);
            }
        }
        while (!q.isEmpty() && out.size() < cap) {
            Block b = q.poll();
            int dist = ((Leaves) b.getBlockData()).getDistance();
            for (int[] d : N6) {
                int x = b.getX() + d[0], y = b.getY() + d[1], z = b.getZ() + d[2];
                if (y < w.getMinHeight() || y >= w.getMaxHeight() || !w.isChunkLoaded(x >> 4, z >> 4)) continue;
                Block n = w.getBlockAt(x, y, z);
                if (!naturalLeaf(n) || ((Leaves) n.getBlockData()).getDistance() <= dist) continue;
                if (!seen.add(wkey(x, y, z))) continue;
                out.add(n);
                q.add(n);
                if (out.size() >= cap) return;
            }
        }
    }

    private static boolean naturalLeaf(Block b) {
        return Tag.LEAVES.isTagged(b.getType()) && b.getBlockData() instanceof Leaves l && !l.isPersistent();
    }

    // ================================================================== /alf lift

    /** Связные непустые блоки от c (6-соседство) в радиусе r → одна структура. */
    public RigidStructure lift(Block c, int r) {
        StructureConfig cf = cfg();
        r = Math.max(1, Math.min(cf.liftMaxRadius, r));
        World w = c.getWorld();
        if (!liftable(c)) return null;
        long r2 = (long) r * r + r;
        Map<Long, Block> found = new LinkedHashMap<>();
        ArrayDeque<Block> q = new ArrayDeque<>();
        found.put(wkey(c.getX(), c.getY(), c.getZ()), c);
        q.add(c);
        while (!q.isEmpty() && found.size() < cf.liftMaxBlocks) {
            Block b = q.poll();
            for (int[] d : N6) {
                int x = b.getX() + d[0], y = b.getY() + d[1], z = b.getZ() + d[2];
                long dx = x - c.getX(), dy = y - c.getY(), dz = z - c.getZ();
                if (dx * dx + dy * dy + dz * dz > r2) continue;
                if (y < w.getMinHeight() || y >= w.getMaxHeight() || !w.isChunkLoaded(x >> 4, z >> 4)) continue;
                long k = wkey(x, y, z);
                if (found.containsKey(k)) continue;
                Block n = w.getBlockAt(x, y, z);
                if (!liftable(n)) continue;
                found.put(k, n);
                q.add(n);
                if (found.size() >= cf.liftMaxBlocks) break;
            }
        }
        // двухблочные (двери, высокие растения): вторая половина едет вместе, а не остаётся сиротой
        for (Block b : new ArrayList<>(found.values())) {
            if (!(b.getBlockData() instanceof Bisected bi)) continue;
            Block o = b.getRelative(0, bi.getHalf() == Bisected.Half.BOTTOM ? 1 : -1, 0);
            long k = wkey(o.getX(), o.getY(), o.getZ());
            if (found.containsKey(k) || o.getType() != b.getType()) continue;
            if (o.getY() < w.getMinHeight() || o.getY() >= w.getMaxHeight() || !liftable(o)) continue;
            if (o.getBlockData() instanceof Bisected ob && ob.getHalf() != bi.getHalf()) found.put(k, o);
        }
        return create(w, found.values(), RigidStructure.Kind.LIFT, new Vector(0, 3, 0), null);
    }

    private static boolean liftable(Block b) {
        Material m = b.getType();
        if (m.isAir() || m == Material.WATER || m == Material.LAVA || m == Material.BUBBLE_COLUMN) return false;
        if (m.getHardness() < 0 || m == Material.BEDROCK) return false;
        return !(b.getState(false) instanceof TileState);
    }

    // ================================================================== тик

    @Override
    public void preStep(long tick) {
        this.tick = tick;
        if (list.isEmpty() && holds.isEmpty()) return;
        Settings sc = rt.cfg();
        holdStep(sc);
        Map<World, List<Player>> playersBy = new IdentityHashMap<>();
        for (Player p : Bukkit.getOnlinePlayers()) playersBy.computeIfAbsent(p.getWorld(), k -> new ArrayList<>()).add(p);
        for (RigidStructure s : list) {
            if (s.body < 0) continue;
            // park-distance <= 0 — никогда не парковать (как у физблоков)
            double park = sc.parkDistance + s.radius;
            boolean near = sc.parkDistance <= 0;
            List<Player> ps = near ? null : playersBy.get(s.pw.world);
            if (ps != null) {
                for (Player p : ps) {
                    double dx = p.getX() - s.x, dz = p.getZ() - s.z;
                    if (dx * dx + dz * dz <= park * park) { near = true; break; }
                }
            }
            if (!near) {
                if (!s.parked) {
                    s.pw.bi.deactivateBody(s.body);
                    s.parked = true;
                }
                continue;
            }
            if (s.parked) {
                s.parked = false;
                s.pw.bi.activateBody(s.body);
            }
            s.asleep = !s.waiting && !s.pw.bi.isActive(s.body);
            double ext = s.radius + 1.5 + Math.min(4.0, s.speed() * PhysicsWorld.DT * 2);
            boolean ready = s.pw.collision.require(s.x - ext, s.y - ext, s.z - ext, s.x + ext, s.y + ext, s.z + ext,
                    tick, sc.sectionBuilds);
            if (!ready) {
                // каждый тик: wake()/захват/удар могли включить тело, пока коллизия вокруг не построена
                s.waiting = true;
                if (s.pw.bi.isActive(s.body)) s.pw.bi.deactivateBody(s.body);
            } else if (s.waiting) {
                s.waiting = false;
                s.pw.bi.activateBody(s.body);
            }
            if (ready && s.launch != null) {
                float[] l = s.launch;
                s.launch = null;
                s.pw.bi.setLinearAndAngularVelocity(s.body, l[0], l[1], l[2], l[3], l[4], l[5]);
                s.pw.bi.activateBody(s.body);
            }
            s.pvx = s.vx; s.pvy = s.vy; s.pvz = s.vz;
        }
    }

    @Override
    public void postStep(long tick) {
        if (list.isEmpty()) return;
        StructureConfig c = cfg();
        for (RigidStructure s : new ArrayList<>(list)) {
            if (s.body < 0 || s.parked || s.waiting) continue;
            if ((tick + s.id) % 40 == 0) ensureEntities(s);
            boolean active = s.pw.bi.isActive(s.body);
            if (!(s.asleep && !active)) {
                readBack(s);
                if (s.y < s.pw.world.getMinHeight() - 64) { remove(s); continue; }
                render(s);
                impact(s, c);
                if (s.body < 0) continue;
            }
            if (!active || (s.speed() < 0.25f && s.spin() < 0.25f)) s.restTicks++;
            else s.restTicks = 0;
            if (s.restTicks == 5) hitboxes(s, true); // улеглась — дотянуть хитбоксы, пропущенные порогом
            if (s.kind == RigidStructure.Kind.TREE && s.holder == null
                    && (s.restTicks >= c.treeRestTicks || tick - s.born > c.treeMaxLifeTicks)) {
                shatter(s, c);
            }
        }
        // перестроенные секции будят спящие структуры рядом
        for (PhysicsWorld pw : rt.worlds()) {
            List<int[]> rebuilt = pw.collision.rebuilt();
            if (rebuilt.isEmpty()) continue;
            for (RigidStructure s : list) {
                if (s.pw != pw || s.body < 0 || !s.asleep) continue;
                for (int[] sec : rebuilt) {
                    double x0 = (sec[0] << 4) - 1 - s.radius, y0 = (sec[1] << 4) - 1 - s.radius, z0 = (sec[2] << 4) - 1 - s.radius;
                    double span = 18 + 2 * s.radius;
                    if (s.x >= x0 && s.x <= x0 + span && s.y >= y0 && s.y <= y0 + span && s.z >= z0 && s.z <= z0 + span) {
                        wake(s);
                        break;
                    }
                }
            }
        }
    }

    private void readBack(RigidStructure s) {
        RVec3 c = s.pw.bi.getCenterOfMassPosition(s.body);
        s.x = c.xx(); s.y = c.yy(); s.z = c.zz();
        s.pw.bi.getRotation(s.body, tmpRot);
        s.rot.set(tmpRot.getX(), tmpRot.getY(), tmpRot.getZ(), tmpRot.getW());
        s.pw.bi.getLinearVelocity(s.body, tmpVel);
        s.vx = tmpVel.getX(); s.vy = tmpVel.getY(); s.vz = tmpVel.getZ();
        s.pw.bi.getAngularVelocity(s.body, tmpVel);
        s.wx = tmpVel.getX(); s.wy = tmpVel.getY(); s.wz = tmpVel.getZ();
    }

    /**
     * Дисплеи стоят в якоре (≈ ЦМ) и телепортируются только когда ЦМ уходит в другой чанк или дальше
     * {@link #REANCHOR}; движение и поворот идут через translation/leftRotation (одна метадата на блок за тик).
     * Хитбоксы двигаются, только если сдвинулись заметно (или раз в 4 тика на мелкие сдвиги).
     */
    private void render(RigidStructure s) {
        double mx = s.x - s.sentX, my = s.y - s.sentY, mz = s.z - s.sentZ;
        boolean moved = Double.isNaN(s.sentX) || mx * mx + my * my + mz * mz > 1e-6;
        boolean rotated = Math.abs(s.rot.dot(s.sentRot)) < 0.999995f;
        if (!moved && !rotated) return;
        World w = s.pw.world;
        double ax = s.x - s.ax, ay = s.y - s.ay, az = s.z - s.az;
        boolean reanchor = Double.isNaN(s.ax) || ax * ax + ay * ay + az * az > REANCHOR * REANCHOR
                || ((int) Math.floor(s.x) >> 4) != ((int) Math.floor(s.ax) >> 4)
                || ((int) Math.floor(s.z) >> 4) != ((int) Math.floor(s.az) >> 4);
        Location at = null;
        if (reanchor) {
            s.ax = s.x; s.ay = s.y; s.az = s.z;
            at = new Location(w, s.x, s.y, s.z);
        }
        ensureEntities(s);
        Quaternionf q = new Quaternionf(s.rot);
        for (RigidStructure.Part p : s.parts) {
            BlockDisplay d = p.display;
            if (d == null) continue;
            if (at != null) d.teleport(at);
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(1);
            d.setTransformation(new Transformation(translation(s, p, q), new Quaternionf(q), ONE, new Quaternionf()));
        }
        hitboxes(s, (tick + s.id) % 4 == 0);
        s.sentX = s.x; s.sentY = s.y; s.sentZ = s.z;
        s.sentRot.set(s.rot);
    }

    /** Двигает хитбоксы, ушедшие от своей точки больше чем на ~0.2 блока; exact — любые заметные сдвиги. */
    private void hitboxes(RigidStructure s, boolean exact) {
        World w = s.pw.world;
        Vector3f off = new Vector3f();
        for (RigidStructure.Part p : s.parts) {
            if (p.hitbox == null) continue;
            s.offset(p, off);
            double hx = s.x + off.x, hy = s.y + off.y - 0.5, hz = s.z + off.z;
            double dx = hx - p.hx, dy = hy - p.hy, dz = hz - p.hz;
            double d2 = Double.isNaN(p.hx) ? 1 : dx * dx + dy * dy + dz * dz;
            if (d2 > 0.04 || (exact && d2 > 1e-4)) {
                p.hitbox.teleport(new Location(w, hx, hy, hz));
                p.hx = hx; p.hy = hy; p.hz = hz;
            }
        }
    }

    private void impact(RigidStructure s, StructureConfig c) {
        float dvx = s.vx - s.pvx, dvy = s.vy - s.pvy, dvz = s.vz - s.pvz;
        double dv = Math.sqrt(dvx * dvx + dvy * dvy + dvz * dvz);
        if (s.holder != null || tick - s.lastHeld < 6 || dv < c.impactThreshold || tick - s.lastImpact < 4 || tick - s.born < 3) return;
        s.lastImpact = tick;
        // точка контакта ≈ блок, дальше всех выдвинутый против Δv (опора толкает тело от себя)
        float nx = (float) (-dvx / dv), ny = (float) (-dvy / dv), nz = (float) (-dvz / dv);
        RigidStructure.Part best = null;
        float bestDot = -Float.MAX_VALUE;
        Vector3f off = new Vector3f();
        for (RigidStructure.Part p : s.parts) {
            if (p.boxes == null) continue;
            s.offset(p, off);
            float dot = off.x * nx + off.y * ny + off.z * nz;
            if (dot > bestDot) { bestDot = dot; best = p; }
        }
        if (best == null) return;
        s.offset(best, off);
        World w = s.pw.world;
        double px = s.x + off.x, py = s.y + off.y, pz = s.z + off.z;
        Location at = new Location(w, px, py, pz);
        float vol = (float) Math.min(2.0, dv / 15.0 + 0.3 + Math.cbrt(s.mass) * 0.05);
        w.playSound(at, best.data.getSoundGroup().getBreakSound(), SoundCategory.BLOCKS, vol, 0.6f + (float) Math.random() * 0.3f);
        w.spawnParticle(Particle.BLOCK, at, (int) Math.min(40, 6 + dv), 0.6, 0.4, 0.6, 0, best.data);
        if (c.fracture && c.fractureMaxBlocks > 0 && dv >= c.fractureThreshold) {
            int n = (int) Math.max(1, Math.min(c.fractureMaxBlocks, dv / c.fractureThreshold * Math.cbrt(s.mass) * 0.5));
            fracture(s, px, py, pz, n);
        }
    }

    /** Откалывает до n блоков у точки контакта в отдельные физблоки и пересобирает форму. */
    private void fracture(RigidStructure s, double px, double py, double pz, int n) {
        int solid = 0;
        for (RigidStructure.Part p : s.parts) if (p.boxes != null) solid++;
        n = Math.min(n, solid - 2);
        if (n <= 0) return;
        Vector3f off = new Vector3f();
        List<RigidStructure.Part> cand = new ArrayList<>();
        Map<RigidStructure.Part, Double> dist = new IdentityHashMap<>();
        for (RigidStructure.Part p : s.parts) {
            if (p.boxes == null) continue;
            s.offset(p, off);
            double dx = s.x + off.x - px, dy = s.y + off.y - py, dz = s.z + off.z - pz;
            double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 <= 3.3) { cand.add(p); dist.put(p, d2); }
        }
        if (cand.isEmpty()) return;
        cand.sort((a, b) -> Double.compare(dist.get(a), dist.get(b)));
        World w = s.pw.world;
        ThreadLocalRandom r = ThreadLocalRandom.current();
        List<double[]> spawns = new ArrayList<>();
        List<BlockData> datas = new ArrayList<>();
        for (int i = 0; i < Math.min(n, cand.size()); i++) {
            RigidStructure.Part p = cand.get(i);
            s.offset(p, off);
            double cx = s.x + off.x, cy = s.y + off.y, cz = s.z + off.z;
            Vec3 pv = s.pw.bi.getPointVelocity(s.body, new RVec3(cx, cy, cz));
            float len = Math.max(0.01f, off.length());
            spawns.add(new double[]{cx, cy, cz, pv.getX() + off.x / len * 2, pv.getY() + 2, pv.getZ() + off.z / len * 2});
            datas.add(p.data);
            p.detached = true;
            removeEntities(p);
        }
        s.parts.removeIf(p -> p.detached);
        ShapeRefC ns = buildShape(s.parts);
        if (ns == null) {
            dropAll(s);
            remove(s);
        } else {
            ShapeRefC old = s.shape;
            s.pw.bi.setShape(s.body, ns, true, EActivation.Activate);
            if (old != null) old.close();
            applyShapeInfo(s, ns);
            s.sentX = Double.NaN;
            s.sentRot.set(0f, 0f, 0f, 0f);
            readBack(s);
        }
        for (int i = 0; i < spawns.size(); i++) {
            double[] sp = spawns.get(i);
            Vector v = new Vector(sp[3], sp[4], sp[5]);
            Vector spin = new Vector(r.nextGaussian() * 5, r.nextGaussian() * 5, r.nextGaussian() * 5);
            if (bm.spawn(w, sp[0], sp[1], sp[2], datas.get(i), v, spin) == null) {
                Material m = datas.get(i).getMaterial();
                if (m.isItem()) w.dropItemNaturally(new Location(w, sp[0], sp[1], sp[2]), new ItemStack(m));
            }
        }
    }

    /** Дерево улеглось: брёвна — предметами (или физблоками), листва рассыпается частицами. */
    private void shatter(RigidStructure s, StructureConfig c) {
        World w = s.pw.world;
        Vector3f off = new Vector3f();
        Sound snd = null;
        for (RigidStructure.Part p : s.parts) {
            s.offset(p, off);
            double x = s.x + off.x, y = s.y + off.y, z = s.z + off.z;
            Material m = p.data.getMaterial();
            if (!w.isChunkLoaded((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4)) {
                // над незагруженным чанком: бревно не теряем — предметом в загруженной точке
                if (!p.leaf && m.isItem()) dropItem(w, fallback(s), m);
                continue;
            }
            Location at = new Location(w, x, y, z);
            if (p.leaf) {
                w.spawnParticle(Particle.BLOCK, at, 4, 0.3, 0.3, 0.3, 0, p.data);
                continue;
            }
            if (p.log && snd == null) snd = p.data.getSoundGroup().getBreakSound();
            if (p.log && c.treeShatterPhysblocks && bm.spawn(w, x, y, z, p.data, null, null) != null) continue;
            if (m.isItem()) dropItem(w, at, m);
        }
        Location com = new Location(w, s.x, s.y, s.z);
        w.playSound(com, snd != null ? snd : Sound.BLOCK_WOOD_BREAK, SoundCategory.BLOCKS, 1.2f, 0.7f);
        w.playSound(com, Sound.BLOCK_AZALEA_LEAVES_BREAK, SoundCategory.BLOCKS, 1f, 0.8f);
        remove(s);
    }

    private void dropAll(RigidStructure s) {
        World w = s.pw.world;
        Vector3f off = new Vector3f();
        for (RigidStructure.Part p : s.parts) {
            Material m = p.data.getMaterial();
            if (!m.isItem()) continue;
            s.offset(p, off);
            double x = s.x + off.x, z = s.z + off.z;
            Location at = w.isChunkLoaded((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4)
                    ? new Location(w, x, s.y + off.y, z) : fallback(s);
            dropItem(w, at, m);
        }
    }

    /**
     * Загруженная точка для предметов, чья цель над незагруженным чанком: ЦМ структуры
     * (его чанк при необходимости грузится синхронно — блоки не должны пропадать).
     */
    private static Location fallback(RigidStructure s) {
        World w = s.pw.world;
        int cx = (int) Math.floor(s.x) >> 4, cz = (int) Math.floor(s.z) >> 4;
        if (!w.isChunkLoaded(cx, cz)) w.getChunkAt(cx, cz);
        return new Location(w, s.x, s.y, s.z);
    }

    /** Дроп с высотой в пределах мира (ниже дна предмет упал бы в пустоту). */
    private static void dropItem(World w, Location at, Material m) {
        double y = Math.max(w.getMinHeight() + 1, Math.min(w.getMaxHeight() - 1, at.getY()));
        w.dropItemNaturally(new Location(w, at.getX(), y, at.getZ()), new ItemStack(m));
    }

    // ================================================================== удаление / возврат в мир

    private void removeEntities(RigidStructure.Part p) {
        if (p.display != null) { byEntity.remove(p.display.getUniqueId()); p.display.remove(); p.display = null; }
        if (p.hitbox != null) { byEntity.remove(p.hitbox.getUniqueId()); p.hitbox.remove(); p.hitbox = null; }
    }

    public void remove(RigidStructure s) {
        if (s.holder != null) holds.remove(s.holder);
        s.holder = null;
        // PhysicsWorld мог быть уже уничтожен (выгрузка мира): тогда тело ушло вместе с ним, нативку не трогаем
        if (s.body >= 0 && rt.existing(s.pw.world) == s.pw) {
            try { s.pw.removeBody(s.body); } catch (Throwable ignored) { }
        }
        s.body = -1;
        if (s.shape != null) { s.shape.close(); s.shape = null; }
        for (RigidStructure.Part p : s.parts) removeEntities(p);
        list.remove(s);
    }

    /**
     * Вернуть структуру в мир: поворот снапается к ближайшим 90°, блоки ставятся в свободные места,
     * иначе выпадают предметами. Брёвна/столбы меняют ось, при повороте вокруг Y — полноценный rotate().
     */
    public void solidify(RigidStructure s) {
        solidify(s, true);
    }

    /**
     * @param mayLoad можно ли синхронно грузить чанк под блоком (нельзя изнутри выгрузки чанка);
     *                если нельзя — блок выпадает предметом в загруженной точке, но не теряется.
     */
    private void solidify(RigidStructure s, boolean mayLoad) {
        World w = s.pw.world;
        int[][] m = snap(s.rot);
        StructureRotation yrot = m[1][1] == 1 ? yRotation(m) : null;
        int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE;
        int x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
        for (RigidStructure.Part p : s.parts) {
            double rx = p.lx + 0.5 - s.comX, ry = p.ly + 0.5 - s.comY, rz = p.lz + 0.5 - s.comZ;
            int bx = (int) Math.floor(s.x + m[0][0] * rx + m[0][1] * ry + m[0][2] * rz);
            int by = (int) Math.floor(s.y + m[1][0] * rx + m[1][1] * ry + m[1][2] * rz);
            int bz = (int) Math.floor(s.z + m[2][0] * rx + m[2][1] * ry + m[2][2] * rz);
            boolean loaded = w.isChunkLoaded(bx >> 4, bz >> 4);
            if (!loaded && mayLoad && by >= w.getMinHeight() && by < w.getMaxHeight()) {
                w.getChunkAt(bx >> 4, bz >> 4);
                loaded = true;
            }
            BlockData data = p.data.clone();
            try {
                if (yrot != null) {
                    if (yrot != StructureRotation.NONE) data.rotate(yrot);
                } else if (data instanceof Orientable o) {
                    Axis na = mapAxis(o.getAxis(), m);
                    if (o.getAxes().contains(na)) o.setAxis(na);
                }
            } catch (Throwable ignored) { }
            boolean placed = false;
            if (loaded && by >= w.getMinHeight() && by < w.getMaxHeight()) {
                Block b = w.getBlockAt(bx, by, bz);
                if (b.getType().isAir() || b.isReplaceable()) {
                    b.setBlockData(data, false);
                    placed = true;
                    x0 = Math.min(x0, bx); y0 = Math.min(y0, by); z0 = Math.min(z0, bz);
                    x1 = Math.max(x1, bx); y1 = Math.max(y1, by); z1 = Math.max(z1, bz);
                }
            }
            if (!placed && data.getMaterial().isItem()) {
                dropItem(w, loaded ? new Location(w, bx + 0.5, by + 0.5, bz + 0.5) : fallback(s), data.getMaterial());
            }
        }
        PhysicsWorld pw = rt.existing(w);
        if (pw != null && x0 <= x1) pw.collision.markDirtyBox(x0, y0, z0, x1, y1, z1);
        remove(s);
    }

    /** Матрица поворота (столбцы — образы локальных осей), округлённая до ближайших осей мира. */
    static int[][] snap(Quaternionf q) {
        Vector3f c0 = q.transform(new Vector3f(1, 0, 0));
        Vector3f c1 = q.transform(new Vector3f(0, 1, 0));
        int i0 = dominant(c0, -1);
        int s0 = c0.get(i0) >= 0 ? 1 : -1;
        int i1 = dominant(c1, i0);
        int s1 = c1.get(i1) >= 0 ? 1 : -1;
        int[] a0 = new int[3], a1 = new int[3];
        a0[i0] = s0;
        a1[i1] = s1;
        int[] a2 = {a0[1] * a1[2] - a0[2] * a1[1], a0[2] * a1[0] - a0[0] * a1[2], a0[0] * a1[1] - a0[1] * a1[0]};
        int[][] m = new int[3][3];
        for (int r = 0; r < 3; r++) { m[r][0] = a0[r]; m[r][1] = a1[r]; m[r][2] = a2[r]; }
        return m;
    }

    private static int dominant(Vector3f v, int skip) {
        int best = -1;
        float bv = -1f;
        for (int i = 0; i < 3; i++) {
            if (i == skip) continue;
            float a = Math.abs(v.get(i));
            if (a > bv) { bv = a; best = i; }
        }
        return best;
    }

    /** Поворот вокруг Y по образу локальной +X (CLOCKWISE_90: +X → +Z). */
    private static StructureRotation yRotation(int[][] m) {
        if (m[0][0] == 1) return StructureRotation.NONE;
        if (m[2][0] == 1) return StructureRotation.CLOCKWISE_90;
        if (m[0][0] == -1) return StructureRotation.CLOCKWISE_180;
        return StructureRotation.COUNTERCLOCKWISE_90;
    }

    private static Axis mapAxis(Axis a, int[][] m) {
        int col = a == Axis.X ? 0 : a == Axis.Y ? 1 : 2;
        if (m[0][col] != 0) return Axis.X;
        if (m[1][col] != 0) return Axis.Y;
        return Axis.Z;
    }

    public void solidifyAll() {
        for (RigidStructure s : new ArrayList<>(list)) solidify(s);
    }

    public void clear() {
        for (RigidStructure s : new ArrayList<>(list)) remove(s);
    }

    /**
     * Выгружается чанк: вернуть в мир все структуры, которые его задевают (описанная окружность + запас,
     * якорь дисплеев тоже рядом), пока соседние чанки ещё загружены. Только по ЦМ — части над уже
     * выгруженными соседями терялись бы.
     */
    public void solidifyChunk(World w, int cx, int cz) {
        double x0 = cx << 4, z0 = cz << 4;
        for (RigidStructure s : new ArrayList<>(list)) {
            if (!s.pw.world.equals(w)) continue;
            double r = s.radius + 2.0;
            double dx = Math.max(0, Math.max(x0 - s.x, s.x - (x0 + 16)));
            double dz = Math.max(0, Math.max(z0 - s.z, s.z - (z0 + 16)));
            boolean anchorHere = !Double.isNaN(s.ax)
                    && ((int) Math.floor(s.ax) >> 4) == cx && ((int) Math.floor(s.az) >> 4) == cz;
            if (dx * dx + dz * dz <= r * r || anchorHere) {
                try { solidify(s, false); } catch (Throwable t) { remove(s); }
            }
        }
    }

    /** Мир выгружается: структуры возвращаются в мир (до сохранения), а не удаляются вместе с блоками. */
    public void removeWorld(World w) {
        for (RigidStructure s : new ArrayList<>(list)) {
            if (!s.pw.world.equals(w)) continue;
            try { solidify(s, true); } catch (Throwable t) {
                plugin.getLogger().warning("[structures] не удалось вернуть структуру при выгрузке мира: " + t);
                remove(s);
            }
        }
    }

    @Override
    public void shutdown() {
        for (RigidStructure s : new ArrayList<>(list)) {
            try { solidify(s); } catch (Throwable t) { remove(s); }
        }
        holds.clear();
    }

    // ================================================================== захват

    public boolean isHolding(Player p) { return holds.containsKey(p.getUniqueId()); }

    public RigidStructure held(Player p) {
        Hold h = holds.get(p.getUniqueId());
        return h == null ? null : h.s;
    }

    public boolean justGrabbed(Player p) {
        Hold h = holds.get(p.getUniqueId());
        return h != null && tick - h.since < 4;
    }

    public boolean grab(Player p, RigidStructure s) {
        if (s.holder != null || s.body < 0) return false;
        release(p);
        bm.release(p);
        Settings c = rt.cfg();
        Hold h = new Hold();
        h.s = s;
        double maxD = Math.max(c.holdMax, s.radius + 2.0);
        h.distance = Math.max(c.holdMin, Math.min(maxD, p.getEyeLocation().toVector().distance(new Vector(s.x, s.y, s.z))));
        h.since = tick;
        s.holder = p.getUniqueId();
        holds.put(p.getUniqueId(), h);
        wake(s);
        p.playSound(p.getLocation(), Sound.ITEM_ARMOR_EQUIP_LEATHER, SoundCategory.PLAYERS, 0.6f, 1.2f);
        return true;
    }

    public RigidStructure release(Player p) {
        Hold h = holds.remove(p.getUniqueId());
        if (h == null) return null;
        h.s.holder = null;
        h.s.lastHeld = tick;
        return h.s;
    }

    public void throwHeld(Player p) {
        RigidStructure s = release(p);
        if (s == null || s.body < 0) return;
        Settings c = rt.cfg();
        Vector dir = p.getEyeLocation().getDirection();
        double sp = c.throwSpeed / Math.max(1.0, Math.sqrt(s.mass) * 0.6);
        Vector v = dir.multiply(sp).add(p.getVelocity().multiply(20));
        ThreadLocalRandom r = ThreadLocalRandom.current();
        float spin = (float) (3.0 / Math.max(1.0, Math.cbrt(s.mass)));
        s.pw.bi.setLinearVelocity(s.body, (float) v.getX(), (float) v.getY(), (float) v.getZ());
        s.pw.bi.setAngularVelocity(s.body, (float) r.nextGaussian() * spin, (float) r.nextGaussian() * spin, (float) r.nextGaussian() * spin);
        wake(s);
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_WITCH_THROW, SoundCategory.PLAYERS, 0.9f, 0.5f);
    }

    public void scroll(Player p, int delta) {
        Hold h = holds.get(p.getUniqueId());
        if (h == null) return;
        Settings c = rt.cfg();
        double maxD = Math.max(c.holdMax, h.s.radius + 2.0);
        h.distance = Math.max(c.holdMin, Math.min(maxD, h.distance + delta * 0.5));
    }

    /** Удар по структуре: импульс в точке попадания по хитбоксу (масса ограничена — тяжёлое еле шевелится). */
    public void punch(Player p, RigidStructure s, Entity clicked, double mul) {
        if (s.body < 0) return;
        Vector eye = p.getEyeLocation().toVector();
        Vector dir = p.getEyeLocation().getDirection();
        Vector point = new Vector(s.x, s.y, s.z);
        if (clicked instanceof Interaction) {
            RayTraceResult hit = clicked.getBoundingBox().rayTrace(eye, dir, 8.0);
            point = hit != null ? hit.getHitPosition() : clicked.getLocation().toVector().add(new Vector(0, 0.5, 0));
        }
        double imp = rt.cfg().punchSpeed * mul * Math.min(s.mass, 6.0);
        Vector j = dir.clone().multiply(imp).add(new Vector(0, imp * 0.25, 0));
        s.pw.bi.addImpulse(s.body, (float) j.getX(), (float) j.getY(), (float) j.getZ(), point.getX(), point.getY(), point.getZ());
        wake(s);
        s.lastHit = tick;
        World w = s.pw.world;
        w.playSound(new Location(w, point.getX(), point.getY(), point.getZ()), Sound.BLOCK_WOOD_HIT, SoundCategory.BLOCKS, 1f, 0.7f);
    }

    public long currentTick() { return tick; }
    public long lastHitTick(RigidStructure s) { return s.lastHit; }

    private void holdStep(Settings c) {
        Iterator<Map.Entry<UUID, Hold>> it = holds.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Hold> e = it.next();
            Hold h = e.getValue();
            RigidStructure s = h.s;
            Player p = Bukkit.getPlayer(e.getKey());
            if (p == null || !p.isOnline() || s.body < 0 || !p.getWorld().equals(s.pw.world) || bm.isHolding(p)) {
                s.holder = null;
                s.lastHeld = tick;
                it.remove();
                continue;
            }
            Location eye = p.getEyeLocation();
            Vector t = eye.toVector().add(eye.getDirection().multiply(h.distance));
            double dx = t.getX() - s.x, dy = t.getY() - s.y, dz = t.getZ() - s.z;
            double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (d > c.holdBreak + s.radius * 0.5) {
                s.holder = null;
                s.lastHeld = tick;
                it.remove();
                continue;
            }
            s.lastHeld = tick;
            if (s.waiting) continue; // ждём коллизию: тело стоит, s.x не обновляется — не толкаем
            double k = c.holdForce / Math.max(1.0, Math.sqrt(s.mass) * 0.5);
            double vx = dx * k, vy = dy * k, vz = dz * k;
            double sp = Math.sqrt(vx * vx + vy * vy + vz * vz);
            if (sp > c.holdMaxSpeed) {
                double f = c.holdMaxSpeed / sp;
                vx *= f; vy *= f; vz *= f;
            }
            vy += c.gravity * PhysicsWorld.DT * 0.5;
            s.pw.bi.setLinearVelocity(s.body, (float) vx, (float) vy, (float) vz);
            s.pw.bi.getAngularVelocity(s.body, tmpVel);
            s.pw.bi.setAngularVelocity(s.body, tmpVel.getX() * 0.6f, tmpVel.getY() * 0.6f, tmpVel.getZ() * 0.6f);
            s.lastHeld = tick;
            wake(s);
        }
    }

    void wake(RigidStructure s) {
        if (s.body >= 0) {
            // пока коллизия грузится, тело включит сам preStep, когда она будет готова
            if (!s.waiting) s.pw.bi.activateBody(s.body);
            s.asleep = false;
            s.parked = false;
            s.restTicks = 0;
        }
    }

    public void removePlayer(UUID id) {
        Hold h = holds.remove(id);
        if (h != null) { h.s.holder = null; h.s.lastHeld = tick; }
    }
}
