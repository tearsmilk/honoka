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
    private static final double PARK_Y = -100_000.0;
    private final Map<Long, Integer> cells = new HashMap<>();
    private int[] next = new int[64];

    PlayerColliders(PhysicsWorld pw) { this.pw = pw; }

    /** points — центры толкаемых тел (x,y,z подряд). */
    public void update(List<Player> players, double[] points, int count, long tick, boolean enabled) {
        if (enabled && count > 0 && !players.isEmpty()) {
            index(points, count);
            for (Player p : players) {
                if (p.getGameMode() == GameMode.SPECTATOR || p.isDead()) continue;
                double px = p.getX(), py = p.getY(), pz = p.getZ();
                double ty = py + 0.9;
                if (!near(points, px, ty, pz)) continue;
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
                    } catch (Throwable t) {
                        continue;
                    } finally {
                        s.close();
                    }
                } else {
                    double ddx = px - pc.x, ddy = ty - pc.y, ddz = pz - pc.z;
                    tmp.set(px, ty, pz);
                    if (pc.parked || ddx * ddx + ddy * ddy + ddz * ddz > 16.0) {
                        pw.bi.setPositionAndRotation(pc.body, tmp, identity, EActivation.Activate);
                        pw.bi.setLinearVelocity(pc.body, 0f, 0f, 0f);
                        pc.parked = false;
                    } else {
                        pw.bi.moveKinematic(pc.body, tmp, identity, PhysicsWorld.DT);
                    }
                }
                pc.x = px; pc.y = ty; pc.z = pz;
                pc.lastNeed = tick;
            }
        }
        // Игрок, которому коллайдер больше не нужен (ушёл, умер, спектатор, сменил мир), сразу
        // убирает его с места: бокс паркуется далеко под миром и усыпляется, а через IDLE_TICKS удаляется.
        Iterator<Map.Entry<UUID, PC>> it = map.entrySet().iterator();
        while (it.hasNext()) {
            PC pc = it.next().getValue();
            if (!enabled || tick - pc.lastNeed > IDLE_TICKS) {
                destroy(pc.body);
                it.remove();
            } else if (pc.lastNeed != tick && !pc.parked) {
                park(pc);
            }
        }
    }

    private void park(PC pc) {
        tmp.set(pc.x, PARK_Y, pc.z);
        pw.bi.setPositionAndRotation(pc.body, tmp, identity, EActivation.DontActivate);
        pw.bi.setLinearVelocity(pc.body, 0f, 0f, 0f);
        pw.bi.deactivateBody(pc.body);
        pc.parked = true;
    }

    /** Разложить точки по ячейкам 16×16 по XZ (связные списки в массиве). */
    private void index(double[] points, int count) {
        cells.clear();
        if (next.length < count) next = new int[Math.max(count, next.length * 2)];
        for (int i = 0; i < count; i++) {
            long c = cell(Math.floorDiv((int) Math.floor(points[i * 3]), 16), Math.floorDiv((int) Math.floor(points[i * 3 + 2]), 16));
            Integer head = cells.put(c, i);
            next[i] = head == null ? -1 : head;
        }
    }

    /** Есть ли точка ближе 8 блоков: радиус ≤ 16, так что хватает своей ячейки и соседних. */
    private boolean near(double[] points, double px, double ty, double pz) {
        int cx = Math.floorDiv((int) Math.floor(px), 16), cz = Math.floorDiv((int) Math.floor(pz), 16);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                Integer head = cells.get(cell(cx + dx, cz + dz));
                for (int i = head == null ? -1 : head; i >= 0; i = next[i]) {
                    double ex = points[i * 3] - px, ey = points[i * 3 + 1] - ty, ez = points[i * 3 + 2] - pz;
                    if (ex * ex + ey * ey + ez * ez <= NEAR_SQ) return true;
                }
            }
        }
        return false;
    }

    private static long cell(int cx, int cz) { return (long) cx << 32 ^ (cz & 0xffffffffL); }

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
        boolean parked;
    }
}
