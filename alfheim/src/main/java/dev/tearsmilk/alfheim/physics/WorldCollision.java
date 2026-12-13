package dev.tearsmilk.alfheim.physics;

import com.github.stephengold.joltjni.Body;
import com.github.stephengold.joltjni.BodyCreationSettings;
import com.github.stephengold.joltjni.MeshShapeSettings;
import com.github.stephengold.joltjni.ShapeRefC;
import com.github.stephengold.joltjni.ShapeResult;
import com.github.stephengold.joltjni.enumerate.EActivation;
import com.github.stephengold.joltjni.enumerate.EMotionType;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** Статическая коллизия мира: по одному мешу на секцию 16³, лениво и с инвалидацией. */
public final class WorldCollision {
    private final PhysicsWorld pw;
    final BlockSampler sampler;
    private final Map<Long, Section> sections = new HashMap<>();
    private final List<int[]> rebuilt = new ArrayList<>();
    private List<Long> verifyQueue = new ArrayList<>();
    private int verifyPos;
    /** Секции, сборка которых не удалась: ключ → тик, раньше которого не пробовать снова. */
    private final Map<Long, Long> retryAt = new HashMap<>();
    private static final long RETRY_TICKS = 20L;
    private int buildsThisTick;
    private long totalBuilds;
    private String lastError = "";

    WorldCollision(PhysicsWorld pw, BlockSampler sampler) {
        this.pw = pw;
        this.sampler = sampler;
    }

    static long key(int cx, int cy, int cz) {
        return (long) (cx & 0x3ffffff) << 38 | (long) (cz & 0x3ffffff) << 12 | (cy & 0xfff);
    }

    static int keyX(long k) { int v = (int) (k >>> 38 & 0x3ffffffL); return (v & 0x2000000) != 0 ? v | 0xfc000000 : v; }
    static int keyZ(long k) { int v = (int) (k >>> 12 & 0x3ffffffL); return (v & 0x2000000) != 0 ? v | 0xfc000000 : v; }
    static int keyY(long k) { int v = (int) (k & 0xfffL); return (v & 0x800) != 0 ? v | 0xfffff000 : v; }

    void beginTick() {
        sampler.beginTick();
        buildsThisTick = 0;
        rebuilt.clear();
    }

    /**
     * Гарантировать меши вокруг AABB. false — у какой-то секции ещё нет ни одного меша (тело стоит ждать).
     * «Грязная» секция со старым мешем считается готовой: старый меш работает, пока новый не построен
     * (перестройка идёт в рамках бюджета maxBuilds, новый меш подменяет старый только при успехе).
     * Никогда не бросает исключений.
     */
    public boolean require(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                           long tick, int maxBuilds) {
        int sx0 = fd16(minX), sx1 = fd16(maxX), sz0 = fd16(minZ), sz1 = fd16(maxZ);
        int sy0 = Math.max(fd16(minY), Math.floorDiv(sampler.minY(), 16));
        int sy1 = Math.min(fd16(maxY), Math.floorDiv(sampler.maxY() - 1, 16));
        boolean ready = true;
        for (int sx = sx0; sx <= sx1; sx++) {
            for (int sz = sz0; sz <= sz1; sz++) {
                boolean loaded = sampler.chunkLoaded(sx, sz);
                for (int sy = sy0; sy <= sy1; sy++) {
                    long k = key(sx, sy, sz);
                    Section s = sections.get(k);
                    if (s != null) {
                        s.lastUsed = tick;
                        if (s.dirty && loaded && buildsThisTick < maxBuilds) build(k, sx, sy, sz, s, tick);
                    } else if (!loaded || buildsThisTick >= maxBuilds || !build(k, sx, sy, sz, null, tick)) {
                        ready = false;
                    }
                }
            }
        }
        return ready;
    }

    /** Построить меш секции и подменить им старый. true — секция теперь построена (old мог быть заменён). */
    private boolean build(long k, int cx, int cy, int cz, Section old, long tick) {
        Long until = retryAt.get(k);
        if (until != null) {
            if (tick < until) return false;
            retryAt.remove(k);
        }
        buildsThisTick++;
        ShapeRefC shape = null;
        int body = -1;
        try {
            SectionMesher.Result r = SectionMesher.mesh(sampler, cx << 4, cy << 4, cz << 4);
            if (r.triangles() != null) {
                if (!pw.hasRoom()) {
                    // При лимите тел старый меш (если есть) остаётся; новых секций не строим.
                    lastError = "достигнут лимит тел Jolt (max-bodies)";
                    retryAt.put(k, tick + RETRY_TICKS);
                    return false;
                }
                MeshShapeSettings mss = new MeshShapeSettings(toDirect(r.triangles()));
                try {
                    ShapeResult res = mss.create();
                    if (res.hasError()) {
                        lastError = res.getError();
                        retryAt.put(k, tick + RETRY_TICKS);
                        return false;
                    }
                    shape = res.get();
                } finally {
                    mss.close();
                }
                BodyCreationSettings bcs = new BodyCreationSettings()
                        .setShape(shape)
                        .setMotionType(EMotionType.Static)
                        .setObjectLayer(Layers.STATIC)
                        .setFriction(0.6f)
                        .setPosition(cx << 4, cy << 4, cz << 4);
                try {
                    Body b = pw.bi.createBody(bcs);
                    body = b.getId();
                    pw.bi.addBody(body, EActivation.DontActivate);
                } finally {
                    bcs.close();
                }
            }
            // Успех: подмена старого меша новым.
            Section s = old != null ? old : new Section();
            removeBody(s);
            s.body = body;
            s.shape = shape;
            s.hash = r.hash();
            s.dirty = false;
            s.lastUsed = tick;
            sections.put(k, s);
            if (body >= 0) pw.noteStaticAdded();
            totalBuilds++;
            rebuilt.add(new int[]{cx, cy, cz});
            return true;
        } catch (Throwable t) {
            lastError = "сборка секции " + cx + "," + cy + "," + cz + ": " + t;
            if (body >= 0) {
                try {
                    if (pw.bi.isAdded(body)) pw.bi.removeBody(body);
                    pw.bi.destroyBody(body);
                } catch (Throwable ignored) {
                    // тело уже недействительно
                }
            }
            if (shape != null) shape.close();
            retryAt.put(k, tick + RETRY_TICKS);
            return false;
        }
    }

    static FloatBuffer toDirect(float[] a) {
        FloatBuffer fb = ByteBuffer.allocateDirect(a.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        fb.put(a).flip();
        return fb;
    }

    private void removeBody(Section s) {
        if (s.body >= 0) {
            pw.bi.removeBody(s.body);
            pw.bi.destroyBody(s.body);
            s.body = -1;
        }
        if (s.shape != null) {
            s.shape.close();
            s.shape = null;
        }
    }

    public void markDirtyBlock(int x, int y, int z) {
        int cx = x >> 4, cy = y >> 4, cz = z >> 4;
        sampler.invalidate(cx, cz);
        markDirty(cx, cy, cz);
        int lx = x & 15, ly = y & 15, lz = z & 15;
        if (lx == 0) markDirty(cx - 1, cy, cz); else if (lx == 15) markDirty(cx + 1, cy, cz);
        if (ly == 0) markDirty(cx, cy - 1, cz); else if (ly == 15) markDirty(cx, cy + 1, cz);
        if (lz == 0) markDirty(cx, cy, cz - 1); else if (lz == 15) markDirty(cx, cy, cz + 1);
    }

    public void markDirtyBox(int x0, int y0, int z0, int x1, int y1, int z1) {
        int sx0 = (x0 >> 4) - 1, sy0 = (y0 >> 4) - 1, sz0 = (z0 >> 4) - 1;
        int sx1 = (x1 >> 4) + 1, sy1 = (y1 >> 4) + 1, sz1 = (z1 >> 4) + 1;
        for (int cx = sx0; cx <= sx1; cx++) for (int cz = sz0; cz <= sz1; cz++) sampler.invalidate(cx, cz);
        for (Map.Entry<Long, Section> e : sections.entrySet()) {
            long k = e.getKey();
            int sx = keyX(k), sy = keyY(k), sz = keyZ(k);
            if (sx >= sx0 && sx <= sx1 && sy >= sy0 && sy <= sy1 && sz >= sz0 && sz <= sz1) e.getValue().dirty = true;
        }
    }

    private void markDirty(int cx, int cy, int cz) {
        Section s = sections.get(key(cx, cy, cz));
        if (s != null) s.dirty = true;
    }

    public void dropChunk(int cx, int cz) {
        sampler.invalidate(cx, cz);
        Iterator<Map.Entry<Long, Section>> it = sections.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, Section> e = it.next();
            if (keyX(e.getKey()) == cx && keyZ(e.getKey()) == cz) {
                removeBody(e.getValue());
                it.remove();
            }
        }
    }

    /**
     * Чанк загрузился: меши самого чанка и четырёх соседей по граням (у них меняется отсечение граней на стыке)
     * помечаются грязными. Диагональные соседи гранями не касаются — их не трогаем.
     * Старые меши продолжают работать до перестройки.
     */
    public void chunkLoaded(int cx, int cz) {
        sampler.invalidate(cx, cz);
        for (Map.Entry<Long, Section> e : sections.entrySet()) {
            int dx = Math.abs(keyX(e.getKey()) - cx), dz = Math.abs(keyZ(e.getKey()) - cz);
            if (dx + dz <= 1) e.getValue().dirty = true;
        }
    }

    public void evict(long tick, long idle) {
        retryAt.values().removeIf(t -> t <= tick);
        Iterator<Map.Entry<Long, Section>> it = sections.entrySet().iterator();
        while (it.hasNext()) {
            Section s = it.next().getValue();
            if (tick - s.lastUsed > idle) {
                removeBody(s);
                it.remove();
            }
        }
    }

    /** Ловит изменения мира, которые не пришли событиями (поршни, вода, плагины). */
    public void verify(long tick, int perTick, long recent) {
        for (int n = 0; n < perTick; n++) {
            if (verifyPos >= verifyQueue.size()) {
                verifyQueue = new ArrayList<>(sections.keySet());
                verifyPos = 0;
                if (verifyQueue.isEmpty()) return;
            }
            long k = verifyQueue.get(verifyPos++);
            Section s = sections.get(k);
            if (s == null || s.dirty || tick - s.lastUsed > recent) continue;
            int cx = keyX(k), cy = keyY(k), cz = keyZ(k);
            if (sampler.chunkLoaded(cx, cz) && SectionMesher.hash(sampler, cx << 4, cy << 4, cz << 4) != s.hash) {
                s.dirty = true;
                markDirty(cx + 1, cy, cz); markDirty(cx - 1, cy, cz);
                markDirty(cx, cy + 1, cz); markDirty(cx, cy - 1, cz);
                markDirty(cx, cy, cz + 1); markDirty(cx, cy, cz - 1);
            }
        }
    }

    public List<int[]> rebuilt() { return rebuilt; }

    void destroyAll() {
        for (Section s : sections.values()) removeBody(s);
        sections.clear();
        retryAt.clear();
        verifyQueue = new ArrayList<>();
        verifyPos = 0;
    }

    public int sectionCount() { return sections.size(); }
    public long totalBuilds() { return totalBuilds; }
    public String lastError() { return lastError; }

    private static int fd16(double v) { return Math.floorDiv((int) Math.floor(v), 16); }

    private static final class Section {
        int body = -1;
        ShapeRefC shape;
        long hash;
        long lastUsed;
        boolean dirty;
    }
}
