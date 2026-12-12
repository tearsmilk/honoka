package dev.tearsmilk.alfheim.physics;

import com.github.stephengold.joltjni.Body;
import com.github.stephengold.joltjni.BodyCreationSettings;
import com.github.stephengold.joltjni.Quat;
import com.github.stephengold.joltjni.RVec3;
import com.github.stephengold.joltjni.enumerate.EActivation;
import com.github.stephengold.joltjni.enumerate.EMotionType;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;

/** Кинематические боксы игроков: игрок толкает «толкаемые» тела телом. */
public final class PlayerColliders {
    private static final double NEAR_SQ = 64.0;
    private static final long IDLE_TICKS = 100L;
    private final PhysicsWorld pw;
    private final Map<UUID, PC> map = new HashMap<>();
    private final Quat identity = new Quat();
    private final RVec3 tmp = new RVec3();

    PlayerColliders(PhysicsWorld pw) { this.pw = pw; }

    /** points — центры толкаемых тел (x,y,z подряд). */
    public void update(List<Player> players, double[] points, int count, long tick, boolean enabled) {
        if (enabled && count > 0) {
            for (Player p : players) {
                if (p.getGameMode() == GameMode.SPECTATOR || p.isDead()) continue;
                double px = p.getX(), py = p.getY(), pz = p.getZ();
                double ty = py + 0.9;
                boolean need = false;
                for (int i = 0; i < count; i++) {
                    double dx = points[i * 3] - px, dy = points[i * 3 + 1] - ty, dz = points[i * 3 + 2] - pz;
                    if (dx * dx + dy * dy + dz * dz <= NEAR_SQ) { need = true; break; }
                }
                if (!need) continue;
                PC pc = map.get(p.getUniqueId());
                if (pc == null) {
                    if (!pw.hasRoom()) continue;
                    BodyCreationSettings s = new BodyCreationSettings()
                            .setShape(pw.rt.playerBox())
                            .setMotionType(EMotionType.Kinematic)
                            .setObjectLayer(Layers.PLAYER)
                            .setPosition(px, ty, pz)
                            .setFriction(0.4f);
                    try {
                        Body b = pw.bi.createBody(s);
                        pc = new PC();
                        pc.body = b.getId();
                        pw.bi.addBody(pc.body, EActivation.Activate);
                        map.put(p.getUniqueId(), pc);
                    } finally {
                        s.close();
                    }
                } else {
                    double ddx = px - pc.x, ddy = ty - pc.y, ddz = pz - pc.z;
                    tmp.set(px, ty, pz);
                    if (ddx * ddx + ddy * ddy + ddz * ddz > 16.0) {
                        pw.bi.setPositionAndRotation(pc.body, tmp, identity, EActivation.Activate);
                        pw.bi.setLinearVelocity(pc.body, 0f, 0f, 0f);
                    } else {
                        pw.bi.moveKinematic(pc.body, tmp, identity, PhysicsWorld.DT);
                    }
                }
                pc.x = px; pc.y = ty; pc.z = pz;
                pc.lastNeed = tick;
            }
        }
        Iterator<Map.Entry<UUID, PC>> it = map.entrySet().iterator();
        while (it.hasNext()) {
            PC pc = it.next().getValue();
            if (!enabled || tick - pc.lastNeed > IDLE_TICKS) {
                destroy(pc.body);
                it.remove();
            } else if (pc.lastNeed != tick) {
                pw.bi.setLinearVelocity(pc.body, 0f, 0f, 0f);
            }
        }
    }

    public void remove(UUID player) {
        PC pc = map.remove(player);
        if (pc != null) destroy(pc.body);
    }

    void destroyAll() {
        for (PC pc : map.values()) destroy(pc.body);
        map.clear();
    }

    public int count() { return map.size(); }

    private void destroy(int id) {
        pw.bi.removeBody(id);
        pw.bi.destroyBody(id);
    }

    private static final class PC {
        int body;
        double x, y, z;
        long lastNeed;
    }
}
