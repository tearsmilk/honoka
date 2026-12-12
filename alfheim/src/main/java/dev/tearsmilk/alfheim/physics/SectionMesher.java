package dev.tearsmilk.alfheim.physics;

import java.util.Arrays;

/** Строит меш коллизии секции 16³: только открытые грани коллизионных боксов блоков. */
public final class SectionMesher {
    public static final float[] FULL = {0f, 0f, 0f, 1f, 1f, 1f};
    public static final float[] EMPTY = new float[0];

    private SectionMesher() {}

    public record Result(float[] triangles, int triangleCount, long hash) {}

    public static Result mesh(BlockSampler s, int ox, int oy, int oz) {
        FloatList out = new FloatList(2048);
        long hash = 0xcbf29ce484222325L;
        for (int ly = 0; ly < 16; ly++) {
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    int x = ox + lx, y = oy + ly, z = oz + lz;
                    float[] b = s.boxes(x, y, z);
                    hash = mix(hash, lx, ly, lz, b);
                    if (b == null || b.length == 0) continue;
                    for (int i = 0; i + 5 < b.length; i += 6) {
                        float x0 = lx + b[i], y0 = ly + b[i + 1], z0 = lz + b[i + 2];
                        float x1 = lx + b[i + 3], y1 = ly + b[i + 4], z1 = lz + b[i + 5];
                        if (!(b[i + 4] >= 1f) || !s.full(x, y + 1, z))
                            quad(out, x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0);
                        if (!(b[i + 1] <= 0f) || !s.full(x, y - 1, z))
                            quad(out, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1);
                        if (!(b[i + 3] >= 1f) || !s.full(x + 1, y, z))
                            quad(out, x1, y0, z0, x1, y1, z0, x1, y1, z1, x1, y0, z1);
                        if (!(b[i] <= 0f) || !s.full(x - 1, y, z))
                            quad(out, x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0);
                        if (!(b[i + 5] >= 1f) || !s.full(x, y, z + 1))
                            quad(out, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1);
                        if (!(b[i + 2] <= 0f) || !s.full(x, y, z - 1))
                            quad(out, x0, y0, z0, x0, y1, z0, x1, y1, z0, x1, y0, z0);
                    }
                }
            }
        }
        int tris = out.size / 9;
        return new Result(tris == 0 ? null : out.toArray(), tris, hash);
    }

    public static long hash(BlockSampler s, int ox, int oy, int oz) {
        long hash = 0xcbf29ce484222325L;
        for (int ly = 0; ly < 16; ly++)
            for (int lz = 0; lz < 16; lz++)
                for (int lx = 0; lx < 16; lx++)
                    hash = mix(hash, lx, ly, lz, s.boxes(ox + lx, oy + ly, oz + lz));
        return hash;
    }

    private static long mix(long h, int lx, int ly, int lz, float[] b) {
        if (b == null || b.length == 0) return h;
        h ^= lx | ly << 4 | lz << 8;
        h *= 0x100000001b3L;
        h ^= b == FULL ? 0x5bd1e995L : Arrays.hashCode(b);
        return h * 0x100000001b3L;
    }

    private static void quad(FloatList o, float ax, float ay, float az, float bx, float by, float bz,
                             float cx, float cy, float cz, float dx, float dy, float dz) {
        o.add9(ax, ay, az, bx, by, bz, cx, cy, cz);
        o.add9(ax, ay, az, cx, cy, cz, dx, dy, dz);
    }

    static final class FloatList {
        float[] a;
        int size;

        FloatList(int cap) { a = new float[Math.max(9, cap)]; }

        void add9(float v0, float v1, float v2, float v3, float v4, float v5, float v6, float v7, float v8) {
            if (size + 9 > a.length) a = Arrays.copyOf(a, a.length * 2);
            a[size] = v0; a[size + 1] = v1; a[size + 2] = v2;
            a[size + 3] = v3; a[size + 4] = v4; a[size + 5] = v5;
            a[size + 6] = v6; a[size + 7] = v7; a[size + 8] = v8;
            size += 9;
        }

        float[] toArray() { return Arrays.copyOf(a, size); }
    }
}
