package dev.tearsmilk.alfheim.structure;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Жадное слияние полных кубов в крупные боксы (x → z → y).
 * Сливаются только клетки с одинаковой плотностью — тогда масса и центр масс остаются точными.
 */
final class BoxMerger {
    /** Бокс в локальных блочных координатах: угол (x,y,z), размеры (sx,sy,sz), плотность = масса блока. */
    record Box(int x, int y, int z, int sx, int sy, int sz, float density) {}

    private static final int BITS = 21;
    private static final long MASK = (1L << BITS) - 1;

    private BoxMerger() {}

    /** Упаковать неотрицательные локальные координаты. */
    static long pack(int x, int y, int z) {
        return (x & MASK) | (y & MASK) << BITS | (z & MASK) << (2 * BITS);
    }

    static int ux(long k) { return (int) (k & MASK); }
    static int uy(long k) { return (int) (k >>> BITS & MASK); }
    static int uz(long k) { return (int) (k >>> (2 * BITS) & MASK); }

    static List<Box> merge(Map<Long, Float> cells) {
        List<Long> order = new ArrayList<>(cells.keySet());
        order.sort((a, b) -> {
            int c = Integer.compare(uy(a), uy(b));
            if (c != 0) return c;
            c = Integer.compare(uz(a), uz(b));
            return c != 0 ? c : Integer.compare(ux(a), ux(b));
        });
        Set<Long> used = new HashSet<>();
        List<Box> out = new ArrayList<>();
        for (long k : order) {
            if (used.contains(k)) continue;
            float d = cells.get(k);
            int x = ux(k), y = uy(k), z = uz(k);
            int sx = 1, sy = 1, sz = 1;
            while (free(cells, used, x + sx, y, z, d)) sx++;
            while (rowFree(cells, used, x, sx, y, z + sz, d)) sz++;
            outer:
            while (true) {
                for (int dz = 0; dz < sz; dz++) {
                    if (!rowFree(cells, used, x, sx, y + sy, z + dz, d)) break outer;
                }
                sy++;
            }
            for (int dy = 0; dy < sy; dy++)
                for (int dz = 0; dz < sz; dz++)
                    for (int dx = 0; dx < sx; dx++) used.add(pack(x + dx, y + dy, z + dz));
            out.add(new Box(x, y, z, sx, sy, sz, d));
        }
        return out;
    }

    private static boolean rowFree(Map<Long, Float> cells, Set<Long> used, int x, int sx, int y, int z, float d) {
        for (int dx = 0; dx < sx; dx++) if (!free(cells, used, x + dx, y, z, d)) return false;
        return true;
    }

    private static boolean free(Map<Long, Float> cells, Set<Long> used, int x, int y, int z, float d) {
        if (x < 0 || y < 0 || z < 0 || x > MASK || y > MASK || z > MASK) return false;
        long k = pack(x, y, z);
        Float v = cells.get(k);
        return v != null && v == d && !used.contains(k);
    }
}
