package dev.tearsmilk.alfheim.physics;

import com.github.stephengold.joltjni.Body;
import com.github.stephengold.joltjni.BodyCreationSettings;
import com.github.stephengold.joltjni.BodyInterface;
import com.github.stephengold.joltjni.BoxShape;
import com.github.stephengold.joltjni.JobSystemThreadPool;
import com.github.stephengold.joltjni.Jolt;
import com.github.stephengold.joltjni.PhysicsSystem;
import com.github.stephengold.joltjni.RVec3;
import com.github.stephengold.joltjni.TempAllocatorMalloc;
import com.github.stephengold.joltjni.enumerate.EActivation;
import com.github.stephengold.joltjni.enumerate.EMotionType;

/** Быстрый самотест: куб падает на пол и должен на нём остановиться. */
final class SelfTest {
    record Outcome(boolean ok, String report) {}

    private SelfTest() {}

    static Outcome run(Layers layers, TempAllocatorMalloc temp, JobSystemThreadPool jobs) {
        PhysicsSystem sys = layers.newSystem(64, 256, 256);
        try {
            sys.setGravity(0f, -24f, 0f);
            BodyInterface bi = sys.getBodyInterface();
            BoxShape floor = new BoxShape(8f, 0.5f, 8f);
            BodyCreationSettings fs = new BodyCreationSettings().setShape(floor)
                    .setMotionType(EMotionType.Static).setObjectLayer(Layers.STATIC).setPosition(0, -0.5, 0);
            Body fb = bi.createBody(fs);
            bi.addBody(fb.getId(), EActivation.DontActivate);
            BoxShape cube = new BoxShape(0.5f, 0.5f, 0.5f);
            BodyCreationSettings cs = new BodyCreationSettings().setShape(cube)
                    .setMotionType(EMotionType.Dynamic).setObjectLayer(Layers.MOVING).setPosition(0, 5, 0);
            Body cb = bi.createBody(cs);
            int id = cb.getId();
            bi.addBody(id, EActivation.Activate);
            sys.optimizeBroadPhase();
            long t0 = System.nanoTime();
            for (int i = 0; i < 80; i++) sys.update(PhysicsWorld.DT, 2, temp, jobs);
            long us = (System.nanoTime() - t0) / 1000;
            RVec3 p = bi.getCenterOfMassPosition(id);
            double y = p.yy();
            fs.close();
            cs.close();
            boolean ok = y > 0.3 && y < 0.7;
            return new Outcome(ok, String.format("куб y=%.3f (ожидалось ~0.5), 80 шагов за %d мкс, %s точность",
                    y, us, Jolt.isDoublePrecision() ? "двойная" : "одинарная"));
        } catch (Throwable t) {
            return new Outcome(false, t.toString());
        } finally {
            sys.forgetMe();
            sys.close();
        }
    }
}
