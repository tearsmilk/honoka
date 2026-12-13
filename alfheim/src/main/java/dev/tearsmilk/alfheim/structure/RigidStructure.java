package dev.tearsmilk.alfheim.structure;

import com.github.stephengold.joltjni.ShapeRefC;
import dev.tearsmilk.alfheim.physics.PhysicsWorld;
import java.util.List;
import java.util.UUID;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Interaction;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Многоблочная жёсткая структура: одно тело Jolt (составная форма из боксов) и по BlockDisplay на блок.
 * Локальная система — от минимального угла исходной области; тело создано с началом координат в этом углу,
 * центр масс (comX..) Jolt сдвигает сам, поэтому дисплеи стоят в центре масс со смещением (блок − ЦМ).
 */
public final class RigidStructure {
    public enum Kind { TREE, LIFT }

    /** Один блок структуры. */
    static final class Part {
        final BlockData data;
        /** Минимальный угол блока в локальных координатах. */
        final int lx, ly, lz;
        final float mass;
        /** Коллизионные боксы в пределах блока; null — без коллизии, {@link StructureManager#FULL} — полный куб. */
        final float[] boxes;
        final boolean log;
        final boolean leaf;
        BlockDisplay display;
        Interaction hitbox;
        /** Части выбран хитбокс (при пропаже Interaction он пересоздаётся). */
        boolean wantsHitbox;
        /** Последняя отправленная позиция хитбокса. */
        double hx = Double.NaN, hy, hz;
        boolean detached;

        Part(BlockData data, int lx, int ly, int lz, float mass, float[] boxes, boolean log, boolean leaf) {
            this.data = data;
            this.lx = lx;
            this.ly = ly;
            this.lz = lz;
            this.mass = mass;
            this.boxes = boxes;
            this.log = log;
            this.leaf = leaf;
        }
    }

    final int id;
    final PhysicsWorld pw;
    final Kind kind;
    final List<Part> parts;
    ShapeRefC shape;
    int body = -1;

    /** Центр масс в локальных координатах. */
    float comX, comY, comZ;
    float mass;
    /** Радиус описанной сферы вокруг центра масс. */
    float radius;

    /** Центр масс в мире. */
    double x, y, z;
    final Quaternionf rot = new Quaternionf();
    float vx, vy, vz, pvx, pvy, pvz;
    float wx, wy, wz;

    double sentX = Double.NaN, sentY, sentZ;
    /** Где стоят сами BlockDisplay: телепортируются только при смене чанка, остальное — translation. */
    double ax = Double.NaN, ay, az;
    final Quaternionf sentRot = new Quaternionf();
    boolean parked;
    boolean waiting;
    boolean asleep;
    UUID holder;
    long born;
    long lastImpact;
    long lastHit;
    long lastHeld = -100;
    int restTicks;
    /** Стартовые скорости (vx,vy,vz,wx,wy,wz): задаются, когда коллизия вокруг готова (ожидание их обнуляет). */
    float[] launch;

    RigidStructure(int id, PhysicsWorld pw, Kind kind, List<Part> parts) {
        this.id = id;
        this.pw = pw;
        this.kind = kind;
        this.parts = parts;
    }

    /** Смещение центра блока от центра масс в мировых осях (с учётом поворота). */
    Vector3f offset(Part p, Vector3f out) {
        out.set(p.lx + 0.5f - comX, p.ly + 0.5f - comY, p.lz + 0.5f - comZ);
        rot.transform(out);
        return out;
    }

    public Kind kind() { return kind; }
    public int size() { return parts.size(); }
    public float mass() { return mass; }
    public double x() { return x; }
    public double y() { return y; }
    public double z() { return z; }
    public boolean held() { return holder != null; }
    public float speed() { return (float) Math.sqrt(vx * vx + vy * vy + vz * vz); }
    float spin() { return (float) Math.sqrt(wx * wx + wy * wy + wz * wz); }
}
