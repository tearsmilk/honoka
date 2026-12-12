package dev.tearsmilk.alfheim.rope;

import org.bukkit.Axis;
import org.bukkit.Location;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Orientable;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Сегменты верёвки — BlockDisplay (цепь или тонкий вытянутый блок) от узла i к узлу i+stride:
 * поворот кватернионом от +Y к направлению сегмента, масштаб по Y = длина сегмента.
 */
final class RopeRenderer {
    static final String TAG = "alfheim_rope";
    private static final Vector3f UP = new Vector3f(0f, 1f, 0f);

    private RopeRenderer() {}

    /** Порог пересылки: смещение узла картинки ~1 см, изменение вектора сегмента ~1 см. */
    private static final double MOVE2 = 1e-4, TURN2 = 1e-4;

    static void spawn(Rope r, RopeSettings.Kind kind) {
        r.displays = new BlockDisplay[r.m];
        for (int j = 0; j < r.m; j++) spawnSegment(r, j, kind);
    }

    private static void spawnSegment(Rope r, int j, RopeSettings.Kind kind) {
        int i0 = r.from(j), i1 = r.to(j);
        BlockData data = kind.block.clone();
        if (data instanceof Orientable o && o.getAxes().contains(Axis.Y)) o.setAxis(Axis.Y);
        Location at = new Location(r.world, r.x[i0], r.y[i0], r.z[i0]);
        Transformation tr = segment(r, i0, i1, kind.thickness);
        r.displays[j] = r.world.spawn(at, BlockDisplay.class, d -> {
            d.setBlock(data);
            d.setPersistent(false);
            d.addScoreboardTag(TAG);
            d.setTeleportDuration(1);
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(1);
            d.setTransformation(tr);
        });
        r.sentX[j] = r.x[i0]; r.sentY[j] = r.y[i0]; r.sentZ[j] = r.z[i0];
        r.sentDx[j] = r.x[i1] - r.x[i0]; r.sentDy[j] = r.y[i1] - r.y[i0]; r.sentDz[j] = r.z[i1] - r.z[i0];
    }

    /** Обновить только сдвинувшиеся куски (телепорт и трансформация — отдельно, каждое по своему порогу). */
    static void update(Rope r, RopeSettings.Kind kind) {
        if (r.displays == null) { spawn(r, kind); return; }
        for (int j = 0; j < r.m; j++) {
            int i0 = r.from(j), i1 = r.to(j);
            BlockDisplay d = r.displays[j];
            if (d == null || !d.isValid()) {
                int cx = (int) Math.floor(r.x[i0]) >> 4, cz = (int) Math.floor(r.z[i0]) >> 4;
                if (r.world.isChunkLoaded(cx, cz)) spawnSegment(r, j, kind);
                continue;
            }
            double mx = r.x[i0] - r.sentX[j], my = r.y[i0] - r.sentY[j], mz = r.z[i0] - r.sentZ[j];
            if (Double.isNaN(r.sentX[j]) || mx * mx + my * my + mz * mz > MOVE2) {
                d.teleport(new Location(r.world, r.x[i0], r.y[i0], r.z[i0]));
                r.sentX[j] = r.x[i0]; r.sentY[j] = r.y[i0]; r.sentZ[j] = r.z[i0];
            }
            double dx = r.x[i1] - r.x[i0], dy = r.y[i1] - r.y[i0], dz = r.z[i1] - r.z[i0];
            double ex = dx - r.sentDx[j], ey = dy - r.sentDy[j], ez = dz - r.sentDz[j];
            if (ex * ex + ey * ey + ez * ez > TURN2) {
                d.setInterpolationDelay(0);
                d.setInterpolationDuration(1);
                d.setTransformation(segment(r, i0, i1, kind.thickness));
                r.sentDx[j] = dx; r.sentDy[j] = dy; r.sentDz[j] = dz;
            }
        }
    }

    static void remove(Rope r) {
        if (r.displays == null) return;
        for (BlockDisplay d : r.displays) if (d != null) d.remove();
        r.displays = null;
    }

    /** Трансформация блока 1×1×1 в «палку» толщины t от узла i к узлу k (центр сечения на оси). */
    static Transformation segment(Rope r, int i, int k, float t) {
        Vector3f seg = new Vector3f((float) (r.x[k] - r.x[i]), (float) (r.y[k] - r.y[i]), (float) (r.z[k] - r.z[i]));
        float len = seg.length();
        Quaternionf rot;
        if (len < 1e-5f) rot = new Quaternionf();
        else {
            seg.div(len);
            rot = seg.y < -0.99999f ? new Quaternionf().rotateX((float) Math.PI) : new Quaternionf().rotationTo(UP, seg);
        }
        Vector3f scale = new Vector3f(t, Math.max(len, 1e-4f), t);
        Vector3f tr = rot.transform(new Vector3f(-0.5f * t, 0f, -0.5f * t));
        return new Transformation(tr, rot, scale, new Quaternionf());
    }
}
