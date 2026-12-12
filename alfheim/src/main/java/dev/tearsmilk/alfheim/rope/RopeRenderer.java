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
 * Сегменты верёвки — BlockDisplay (цепь или тонкий вытянутый блок) от узла i к узлу i+1:
 * поворот кватернионом от +Y к направлению сегмента, масштаб по Y = длина сегмента.
 */
final class RopeRenderer {
    static final String TAG = "alfheim_rope";
    private static final Vector3f UP = new Vector3f(0f, 1f, 0f);

    private RopeRenderer() {}

    static void spawn(Rope r, RopeSettings.Kind kind) {
        r.displays = new BlockDisplay[r.n];
        for (int i = 0; i < r.n; i++) spawnSegment(r, i, kind);
    }

    private static void spawnSegment(Rope r, int i, RopeSettings.Kind kind) {
        BlockData data = kind.block.clone();
        if (data instanceof Orientable o && o.getAxes().contains(Axis.Y)) o.setAxis(Axis.Y);
        Location at = new Location(r.world, r.x[i], r.y[i], r.z[i]);
        Transformation tr = segment(r, i, kind.thickness);
        r.displays[i] = r.world.spawn(at, BlockDisplay.class, d -> {
            d.setBlock(data);
            d.setPersistent(false);
            d.addScoreboardTag(TAG);
            d.setTeleportDuration(1);
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(1);
            d.setTransformation(tr);
        });
        r.sentX[i] = r.x[i]; r.sentY[i] = r.y[i]; r.sentZ[i] = r.z[i];
        r.sentDx[i] = r.x[i + 1] - r.x[i]; r.sentDy[i] = r.y[i + 1] - r.y[i]; r.sentDz[i] = r.z[i + 1] - r.z[i];
    }

    static void update(Rope r, RopeSettings.Kind kind) {
        if (r.displays == null) { spawn(r, kind); return; }
        for (int i = 0; i < r.n; i++) {
            BlockDisplay d = r.displays[i];
            if (d == null || !d.isValid()) {
                int cx = (int) Math.floor(r.x[i]) >> 4, cz = (int) Math.floor(r.z[i]) >> 4;
                if (r.world.isChunkLoaded(cx, cz)) spawnSegment(r, i, kind);
                continue;
            }
            double mx = r.x[i] - r.sentX[i], my = r.y[i] - r.sentY[i], mz = r.z[i] - r.sentZ[i];
            if (Double.isNaN(r.sentX[i]) || mx * mx + my * my + mz * mz > 1e-6) {
                d.teleport(new Location(r.world, r.x[i], r.y[i], r.z[i]));
                r.sentX[i] = r.x[i]; r.sentY[i] = r.y[i]; r.sentZ[i] = r.z[i];
            }
            double dx = r.x[i + 1] - r.x[i], dy = r.y[i + 1] - r.y[i], dz = r.z[i + 1] - r.z[i];
            double ex = dx - r.sentDx[i], ey = dy - r.sentDy[i], ez = dz - r.sentDz[i];
            if (ex * ex + ey * ey + ez * ez > 1e-6) {
                d.setInterpolationDelay(0);
                d.setInterpolationDuration(1);
                d.setTransformation(segment(r, i, kind.thickness));
                r.sentDx[i] = dx; r.sentDy[i] = dy; r.sentDz[i] = dz;
            }
        }
    }

    static void remove(Rope r) {
        if (r.displays == null) return;
        for (BlockDisplay d : r.displays) if (d != null) d.remove();
        r.displays = null;
    }

    /** Трансформация блока 1×1×1 в «палку» толщины t от узла i к узлу i+1 (центр сечения на оси). */
    static Transformation segment(Rope r, int i, float t) {
        Vector3f seg = new Vector3f((float) (r.x[i + 1] - r.x[i]), (float) (r.y[i + 1] - r.y[i]), (float) (r.z[i + 1] - r.z[i]));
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
