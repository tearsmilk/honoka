package dev.tearsmilk.alfheim.rope;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.util.BoundingBox;

/**
 * Столкновение узлов верёвки с миром: точка против коллизионных боксов блоков (выталкивание
 * по наименьшему проникновению + трение). Боксы кэшируются по BlockData и по позиции на тик.
 */
final class RopeCollider {
    static final float[] EMPTY = new float[0];
    static final float[] FULL = {0, 0, 0, 1, 1, 1};

    private final World world;
    private final int minY, maxY;
    private final Map<BlockData, float[]> shapes = new HashMap<>();
    private final Map<Long, float[]> tickCache = new HashMap<>();

    RopeCollider(World world) {
        this.world = world;
        this.minY = world.getMinHeight();
        this.maxY = world.getMaxHeight();
    }

    void beginTick() {
        tickCache.clear();
        if (shapes.size() > 4096) shapes.clear();
    }

    float[] boxes(int x, int y, int z) {
        if (y < minY || y >= maxY) return EMPTY;
        long k = ((long) x & 0x3FFFFFFL) << 38 | ((long) z & 0x3FFFFFFL) << 12 | (y & 0xFFFL);
        float[] c = tickCache.get(k);
        if (c != null) return c;
        if (!world.isChunkLoaded(x >> 4, z >> 4)) c = EMPTY;
        else {
            BlockData bd = world.getBlockAt(x, y, z).getBlockData();
            if (positional(bd.getMaterial())) c = compute(bd, x, y, z);
            else {
                c = shapes.get(bd);
                if (c == null) { c = compute(bd, x, y, z); shapes.put(bd, c); }
            }
        }
        tickCache.put(k, c);
        return c;
    }

    private static boolean positional(Material m) {
        return m == Material.BAMBOO || m == Material.POINTED_DRIPSTONE || m == Material.MOVING_PISTON
                || Tag.SHULKER_BOXES.isTagged(m);
    }

    private float[] compute(BlockData bd, int x, int y, int z) {
        if (bd.getMaterial().isAir()) return EMPTY;
        try {
            Collection<BoundingBox> bs = bd.getCollisionShape(new Location(world, x, y, z)).getBoundingBoxes();
            if (bs.isEmpty()) return EMPTY;
            float[] out = new float[bs.size() * 6];
            int i = 0;
            for (BoundingBox b : bs) {
                out[i++] = (float) b.getMinX(); out[i++] = (float) b.getMinY(); out[i++] = (float) b.getMinZ();
                out[i++] = (float) b.getMaxX(); out[i++] = (float) b.getMaxY(); out[i++] = (float) b.getMaxZ();
            }
            return out;
        } catch (Throwable t) {
            return bd.isOccluding() ? FULL : EMPTY;
        }
    }

    /** Вытолкнуть узел i из блоков. true — был контакт. */
    boolean push(Rope r, int i, double rad, double friction) {
        double px = r.x[i], py = r.y[i], pz = r.z[i];
        double sx = 0, sy = 0, sz = 0;
        boolean hit = false;
        for (int pass = 0; pass < 2; pass++) {
            boolean moved = false;
            int x0 = (int) Math.floor(px - rad), x1 = (int) Math.floor(px + rad);
            int y0 = (int) Math.floor(py - rad), y1 = (int) Math.floor(py + rad);
            int z0 = (int) Math.floor(pz - rad), z1 = (int) Math.floor(pz + rad);
            for (int bx = x0; bx <= x1; bx++) for (int by = y0; by <= y1; by++) for (int bz = z0; bz <= z1; bz++) {
                float[] b = boxes(bx, by, bz);
                for (int k = 0; k + 5 < b.length; k += 6) {
                    double minX = bx + b[k] - rad, maxX = bx + b[k + 3] + rad;
                    double minY = by + b[k + 1] - rad, maxY = by + b[k + 4] + rad;
                    double minZ = bz + b[k + 2] - rad, maxZ = bz + b[k + 5] + rad;
                    if (px <= minX || px >= maxX || py <= minY || py >= maxY || pz <= minZ || pz >= maxZ) continue;
                    // наименьшее проникновение; верх чуть предпочтительнее (верёвка ложится на блоки)
                    double best = maxY - py - 0.02, dx = 0, dy = maxY - py, dz = 0;
                    double d;
                    if ((d = py - minY) < best) { best = d; dx = 0; dy = -d; dz = 0; }
                    if ((d = px - minX) < best) { best = d; dx = -d; dy = 0; dz = 0; }
                    if ((d = maxX - px) < best) { best = d; dx = d; dy = 0; dz = 0; }
                    if ((d = pz - minZ) < best) { best = d; dx = 0; dy = 0; dz = -d; }
                    if ((d = maxZ - pz) < best) { dx = 0; dy = 0; dz = d; }
                    px += dx; py += dy; pz += dz;
                    sx += dx; sy += dy; sz += dz;
                    hit = moved = true;
                }
            }
            if (!moved) break;
        }
        if (!hit) return false;
        r.x[i] = px; r.y[i] = py; r.z[i] = pz;
        double sl = Math.sqrt(sx * sx + sy * sy + sz * sz);
        if (sl > 1e-9) {
            double nx = sx / sl, ny = sy / sl, nz = sz / sl;
            double vx = px - r.px[i], vy = py - r.py[i], vz = pz - r.pz[i];
            double vn = vx * nx + vy * ny + vz * nz;
            double tx = vx - vn * nx, ty = vy - vn * ny, tz = vz - vn * nz;
            if (vn < 0) vn = 0;
            double f = 1.0 - friction;
            tx *= f; ty *= f; tz *= f;
            r.px[i] = px - (tx + vn * nx);
            r.py[i] = py - (ty + vn * ny);
            r.pz[i] = pz - (tz + vn * nz);
        }
        return true;
    }
}
