package dev.tearsmilk.alfheim.physics;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.util.BoundingBox;

/**
 * Читает коллизионные боксы блоков через снапшоты чанков.
 * Снапшот берётся лениво (только когда секцию реально строят/проверяют) и живёт до SNAPSHOT_TTL тиков:
 * изменения, о которых сообщают события, сбрасывают его сразу через {@link #invalidate},
 * а «тихие» изменения (поршни, вода, другие плагины) ловит verify, как только снапшот устареет.
 */
public final class BlockSampler {
    private final World world;
    private final int minY;
    private final int maxY;
    private final Map<BlockData, float[]> shapes;
    private static final int SNAPSHOT_TTL = 40;
    private final Map<Long, Snap> snaps = new HashMap<>();
    private final Map<Long, Boolean> missing = new HashMap<>();
    private int tick;

    private record Snap(ChunkSnapshot snap, int taken) {}

    BlockSampler(World world, Map<BlockData, float[]> shapeCache) {
        this.world = world;
        this.minY = world.getMinHeight();
        this.maxY = world.getMaxHeight();
        this.shapes = shapeCache;
    }

    void beginTick() {
        tick++;
        snaps.values().removeIf(sn -> tick - sn.taken() > SNAPSHOT_TTL);
        missing.clear();
    }

    /** Сбросить снапшот чанка (блок изменился в этом тике). */
    void invalidate(int cx, int cz) {
        long k = (long) cx << 32 ^ (cz & 0xffffffffL);
        snaps.remove(k);
        missing.remove(k);
    }

    int minY() { return minY; }
    int maxY() { return maxY; }

    boolean chunkLoaded(int cx, int cz) { return world.isChunkLoaded(cx, cz); }

    public boolean full(int x, int y, int z) { return boxes(x, y, z) == SectionMesher.FULL; }

    public float[] boxes(int x, int y, int z) {
        if (y < minY || y >= maxY) return SectionMesher.EMPTY;
        ChunkSnapshot s = snapshot(x >> 4, z >> 4);
        if (s == null) return SectionMesher.EMPTY;
        BlockData bd = s.getBlockData(x & 15, y, z & 15);
        if (positional(bd.getMaterial())) return compute(bd, x, y, z);
        float[] c = shapes.get(bd);
        if (c == null) {
            c = compute(bd, x, y, z);
            shapes.put(bd, c);
        }
        return c;
    }

    private static boolean positional(Material m) {
        return m == Material.BAMBOO || m == Material.POINTED_DRIPSTONE || m == Material.MOVING_PISTON
                || Tag.SHULKER_BOXES.isTagged(m);
    }

    private ChunkSnapshot snapshot(int cx, int cz) {
        long k = (long) cx << 32 ^ (cz & 0xffffffffL);
        Snap sn = snaps.get(k);
        if (sn != null) return sn.snap();
        if (missing.containsKey(k)) return null;
        if (!world.isChunkLoaded(cx, cz)) {
            missing.put(k, Boolean.TRUE);
            return null;
        }
        ChunkSnapshot s = world.getChunkAt(cx, cz).getChunkSnapshot(false, false, false);
        snaps.put(k, new Snap(s, tick));
        return s;
    }

    private float[] compute(BlockData bd, int x, int y, int z) {
        if (bd.getMaterial().isAir()) return SectionMesher.EMPTY;
        try {
            Collection<BoundingBox> boxes = bd.getCollisionShape(new Location(world, x, y, z)).getBoundingBoxes();
            if (boxes.isEmpty()) return SectionMesher.EMPTY;
            float[] out = new float[boxes.size() * 6];
            int i = 0;
            for (BoundingBox b : boxes) {
                out[i++] = (float) b.getMinX();
                out[i++] = (float) b.getMinY();
                out[i++] = (float) b.getMinZ();
                out[i++] = (float) b.getMaxX();
                out[i++] = (float) b.getMaxY();
                out[i++] = (float) b.getMaxZ();
            }
            if (out.length == 6 && near(out[0], 0) && near(out[1], 0) && near(out[2], 0)
                    && near(out[3], 1) && near(out[4], 1) && near(out[5], 1)) return SectionMesher.FULL;
            return out;
        } catch (Throwable t) {
            return bd.isOccluding() ? SectionMesher.FULL : SectionMesher.EMPTY;
        }
    }

    private static boolean near(float v, float w) { return Math.abs(v - w) < 1e-4f; }
}
