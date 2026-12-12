package dev.tearsmilk.alfheim.ragdoll;

import com.github.stephengold.joltjni.Body;
import com.github.stephengold.joltjni.BoxShape;
import com.github.stephengold.joltjni.CollisionGroup;
import com.github.stephengold.joltjni.GroupFilterTableRef;
import com.github.stephengold.joltjni.Quat;
import com.github.stephengold.joltjni.RVec3;
import com.github.stephengold.joltjni.SwingTwistConstraintSettings;
import com.github.stephengold.joltjni.TwoBodyConstraintRef;
import com.github.stephengold.joltjni.Vec3;
import com.github.stephengold.joltjni.enumerate.EActivation;
import com.github.stephengold.joltjni.enumerate.EConstraintSpace;
import com.github.stephengold.joltjni.enumerate.EMotionType;
import dev.tearsmilk.alfheim.Settings;
import dev.tearsmilk.alfheim.physics.Layers;
import dev.tearsmilk.alfheim.physics.PhysicsWorld;
import java.util.ArrayList;
import java.util.List;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Физика гуманоидной куклы: 6 боксов Jolt (голова, торс, руки, ноги) + SwingTwist-связи.
 * Локальная система: ноги в начале координат, +X — правая сторона, −Z — лицо (как у головы-предмета).
 */
final class Ragdoll {
    static final int HEAD = 0, TORSO = 1, ARM_R = 2, ARM_L = 3, LEG_R = 4, LEG_L = 5, N = 6;

    /** Полуразмеры частей, блоки (голова 0.5³, торс 0.5×0.75×0.25, конечности 0.25×0.75×0.25). */
    static final float[][] HALF = {
            {0.25f, 0.25f, 0.25f}, {0.25f, 0.375f, 0.125f},
            {0.125f, 0.375f, 0.125f}, {0.125f, 0.375f, 0.125f},
            {0.125f, 0.375f, 0.125f}, {0.125f, 0.375f, 0.125f}};
    /** Центры частей в стойке, от ступней. */
    static final float[][] CENTER = {
            {0f, 1.75f, 0f}, {0f, 1.125f, 0f},
            {0.375f, 1.125f, 0f}, {-0.375f, 1.125f, 0f},
            {0.125f, 0.375f, 0f}, {-0.125f, 0.375f, 0f}};
    static final float[] MASS = {5f, 30f, 5f, 5f, 9f, 9f};
    static final float TOTAL_MASS;

    static {
        float m = 0;
        for (float x : MASS) m += x;
        TOTAL_MASS = m;
    }

    /** Связь: родитель, ребёнок, шарнир, ось кручения, ось плоскости, конусы и кручение (градусы). */
    private record Joint(int parent, int child, float px, float py, float pz,
                         float tx, float ty, float tz, float lx, float ly, float lz,
                         float normalCone, float planeCone, float twistMin, float twistMax) {}

    private static final Joint[] JOINTS = {
            // шея: кивок/наклон ±40°, поворот ±60°
            new Joint(TORSO, HEAD, 0f, 1.5f, 0f, 0f, 1f, 0f, 1f, 0f, 0f, 40f, 40f, -60f, 60f),
            // плечи: вперёд/назад 95°, вбок 75°, кручение ±35°
            new Joint(TORSO, ARM_R, 0.375f, 1.45f, 0f, 0f, -1f, 0f, 0f, 0f, 1f, 95f, 75f, -35f, 35f),
            new Joint(TORSO, ARM_L, -0.375f, 1.45f, 0f, 0f, -1f, 0f, 0f, 0f, 1f, 95f, 75f, -35f, 35f),
            // бёдра: вперёд/назад 60°, вбок 25°, кручение ±15°
            new Joint(TORSO, LEG_R, 0.125f, 0.75f, 0f, 0f, -1f, 0f, 0f, 0f, 1f, 60f, 25f, -15f, 15f),
            new Joint(TORSO, LEG_L, -0.125f, 0.75f, 0f, 0f, -1f, 0f, 0f, 0f, 1f, 60f, 25f, -15f, 15f),
    };

    final PhysicsWorld pw;
    final int[] ids = new int[N];
    private final List<TwoBodyConstraintRef> joints = new ArrayList<>();
    final double[][] pos = new double[N][3];
    final Quaternionf[] rot = new Quaternionf[N];
    private final RVec3 tmpPos = new RVec3();
    private final Quat tmpRot = new Quat();
    private final Vec3 tmpVel = new Vec3();
    private boolean frozen;

    private Ragdoll(PhysicsWorld pw) {
        this.pw = pw;
        for (int i = 0; i < N; i++) { rot[i] = new Quaternionf(); ids[i] = -1; }
    }

    /** Поворот куклы по yaw Minecraft (лицо смотрит туда же, куда смотрел игрок/моб). */
    static Quaternionf facing(float yawDeg) {
        return new Quaternionf().rotationY((float) (Math.PI - Math.toRadians(yawDeg)));
    }

    /**
     * Создать куклу стоя, ступни в (fx,fy,fz). vel — общая скорость (блоки/с), spin — угловая скорость торса.
     * null — нет места в мире Jolt.
     */
    static Ragdoll create(PhysicsWorld pw, Settings cfg, BoxShape[] shapes, GroupFilterTableRef filter, int group,
                          double fx, double fy, double fz, Quaternionf q, Vector3f vel, Vector3f spin) {
        Ragdoll rd = new Ragdoll(pw);
        Body[] bodies = new Body[N];
        for (int i = 0; i < N; i++) {
            Vector3f c = q.transform(new Vector3f(CENTER[i][0], CENTER[i][1], CENTER[i][2]));
            PhysicsWorld.BodySpec s = new PhysicsWorld.BodySpec();
            s.shape = shapes[i];
            s.layer = Layers.MOVING;
            s.group = new CollisionGroup(filter, group, i);
            s.x = fx + c.x; s.y = fy + c.y; s.z = fz + c.z;
            s.qx = q.x; s.qy = q.y; s.qz = q.z; s.qw = q.w;
            // вращение торса добавляет конечностям касательную скорость
            Vector3f tang = new Vector3f(spin).cross(new Vector3f(CENTER[i][0], CENTER[i][1] - CENTER[TORSO][1], CENTER[i][2]).rotate(q));
            s.vx = vel.x + tang.x; s.vy = vel.y + tang.y; s.vz = vel.z + tang.z;
            s.wx = spin.x; s.wy = spin.y; s.wz = spin.z;
            s.mass = MASS[i];
            s.friction = 0.8f;
            s.restitution = 0.05f;
            s.linearDamping = 0.1f;
            s.angularDamping = 0.6f;
            bodies[i] = pw.createBodyObject(s, cfg);
            if (bodies[i] == null) {
                rd.destroy();
                return null;
            }
            rd.ids[i] = bodies[i].getId();
        }
        for (Joint j : JOINTS) {
            Vector3f p = q.transform(new Vector3f(j.px, j.py, j.pz));
            Vector3f twist = q.transform(new Vector3f(j.tx, j.ty, j.tz));
            Vector3f plane = q.transform(new Vector3f(j.lx, j.ly, j.lz));
            SwingTwistConstraintSettings st = new SwingTwistConstraintSettings();
            try {
                st.setSpace(EConstraintSpace.WorldSpace);
                st.setPosition1(fx + p.x, fy + p.y, fz + p.z);
                st.setPosition2(fx + p.x, fy + p.y, fz + p.z);
                st.setTwistAxis1(twist.x, twist.y, twist.z);
                st.setTwistAxis2(twist.x, twist.y, twist.z);
                st.setPlaneAxis1(plane.x, plane.y, plane.z);
                st.setPlaneAxis2(plane.x, plane.y, plane.z);
                st.setNormalHalfConeAngle((float) Math.toRadians(j.normalCone));
                st.setPlaneHalfConeAngle((float) Math.toRadians(j.planeCone));
                st.setTwistMinAngle((float) Math.toRadians(j.twistMin));
                st.setTwistMaxAngle((float) Math.toRadians(j.twistMax));
                st.setMaxFrictionTorque(1.5f);
                TwoBodyConstraintRef ref = pw.addConstraint(st, bodies[j.parent], bodies[j.child]);
                if (ref == null) {
                    rd.destroy();
                    return null;
                }
                rd.joints.add(ref);
            } finally {
                st.close();
            }
        }
        rd.readBack();
        return rd;
    }

    void readBack() {
        for (int i = 0; i < N; i++) {
            pw.bi.getPositionAndRotation(ids[i], tmpPos, tmpRot);
            pos[i][0] = tmpPos.xx();
            pos[i][1] = tmpPos.yy();
            pos[i][2] = tmpPos.zz();
            rot[i].set(tmpRot.getX(), tmpRot.getY(), tmpRot.getZ(), tmpRot.getW());
        }
    }

    boolean active() {
        for (int id : ids) if (pw.bi.isActive(id)) return true;
        return false;
    }

    void activate() {
        if (frozen) return;
        for (int id : ids) pw.bi.activateBody(id);
    }

    /** Скорости частей на момент заморозки (линейная xyz, угловая xyz) — возвращаются при разморозке. */
    private final float[][] savedVel = new float[N][6];

    /**
     * Заморозить (кинематика, на месте) — пока вокруг не построен меш мира или рядом нет игроков.
     * Скорости запоминаются и восстанавливаются: летящая кукла продолжает полёт, а не падает с места.
     */
    void freeze(boolean on) {
        if (on == frozen) return;
        frozen = on;
        for (int i = 0; i < N; i++) {
            int id = ids[i];
            float[] sv = savedVel[i];
            if (on) {
                pw.bi.getLinearVelocity(id, tmpVel);
                sv[0] = tmpVel.getX(); sv[1] = tmpVel.getY(); sv[2] = tmpVel.getZ();
                pw.bi.getAngularVelocity(id, tmpVel);
                sv[3] = tmpVel.getX(); sv[4] = tmpVel.getY(); sv[5] = tmpVel.getZ();
                pw.bi.setLinearVelocity(id, 0f, 0f, 0f);
                pw.bi.setAngularVelocity(id, 0f, 0f, 0f);
            }
            pw.bi.setMotionType(id, on ? EMotionType.Kinematic : EMotionType.Dynamic,
                    on ? EActivation.DontActivate : EActivation.Activate);
            if (!on) {
                pw.bi.setLinearVelocity(id, sv[0], sv[1], sv[2]);
                pw.bi.setAngularVelocity(id, sv[3], sv[4], sv[5]);
            }
        }
    }

    boolean frozen() { return frozen; }

    void setVelocity(int part, double vx, double vy, double vz) {
        pw.bi.setLinearVelocity(ids[part], (float) vx, (float) vy, (float) vz);
    }

    Vec3 velocity(int part) {
        pw.bi.getLinearVelocity(ids[part], tmpVel);
        return tmpVel;
    }

    void dampSpin(int part, float k) {
        pw.bi.getAngularVelocity(ids[part], tmpVel);
        pw.bi.setAngularVelocity(ids[part], tmpVel.getX() * k, tmpVel.getY() * k, tmpVel.getZ() * k);
    }

    void impulse(int part, double ix, double iy, double iz, double px, double py, double pz) {
        pw.bi.addImpulse(ids[part], (float) ix, (float) iy, (float) iz, px, py, pz);
    }

    /** Одинаковая добавка скорости всем частям (блоки/с). */
    void kick(double vx, double vy, double vz) {
        for (int i = 0; i < N; i++) {
            pw.bi.addImpulse(ids[i], (float) (vx * MASS[i]), (float) (vy * MASS[i]), (float) (vz * MASS[i]),
                    pos[i][0], pos[i][1], pos[i][2]);
        }
    }

    double speed(int part) {
        Vec3 v = velocity(part);
        return Math.sqrt(v.getX() * v.getX() + v.getY() * v.getY() + v.getZ() * v.getZ());
    }

    void destroy() {
        for (TwoBodyConstraintRef c : joints) {
            try { pw.removeConstraint(c); } catch (Throwable ignored) { }
        }
        joints.clear();
        for (int i = 0; i < N; i++) {
            if (ids[i] < 0) continue;
            try { pw.removeBody(ids[i]); } catch (Throwable ignored) { }
            ids[i] = -1;
        }
    }

    /**
     * Луч (в мировых координатах) против бокса части: расстояние до входа или -1.
     * pad — запас к полуразмерам (чтобы по тонким частям было легче попасть).
     */
    double ray(int part, double ox, double oy, double oz, double dx, double dy, double dz, double max, double pad) {
        Quaternionf inv = new Quaternionf(rot[part]).conjugate();
        Vector3f o = inv.transform(new Vector3f((float) (ox - pos[part][0]), (float) (oy - pos[part][1]), (float) (oz - pos[part][2])));
        Vector3f d = inv.transform(new Vector3f((float) dx, (float) dy, (float) dz));
        float[] oo = {o.x, o.y, o.z}, dd = {d.x, d.y, d.z};
        double t0 = 0, t1 = max;
        for (int k = 0; k < 3; k++) {
            double h = HALF[part][k] + pad;
            if (Math.abs(dd[k]) < 1e-7) {
                if (Math.abs(oo[k]) > h) return -1;
            } else {
                double a = (-h - oo[k]) / dd[k], b = (h - oo[k]) / dd[k];
                t0 = Math.max(t0, Math.min(a, b));
                t1 = Math.min(t1, Math.max(a, b));
                if (t0 > t1) return -1;
            }
        }
        return t0;
    }
}
