package dev.tearsmilk.alfheim.rope;

import dev.tearsmilk.alfheim.block.PhysBlock;
import java.util.UUID;

/** Конец верёвки: точка мира, игрок, физблок или свободный. */
final class RopeEnd {
    enum Kind { POINT, PLAYER, BODY, FREE }

    Kind kind;
    /** Текущее положение в мире (обновляется каждый тик). */
    double x, y, z;
    /** Скорость кинематического конца (игрок), блоков/с. */
    double vx, vy, vz;

    UUID player;
    /** Игрок качается на верёвке (а не тащит её за собой). */
    boolean swing;
    long since;
    double ppx, ppy, ppz;
    boolean hasPrev;

    PhysBlock block;
    /** Точка крепления в системе координат физблока. */
    float lx, ly, lz;

    private RopeEnd(Kind k) { this.kind = k; }

    static RopeEnd point(double x, double y, double z) {
        RopeEnd e = new RopeEnd(Kind.POINT);
        e.x = x; e.y = y; e.z = z;
        return e;
    }

    static RopeEnd player(UUID id, long tick) {
        RopeEnd e = new RopeEnd(Kind.PLAYER);
        e.player = id;
        e.since = tick;
        return e;
    }

    static RopeEnd body(PhysBlock pb, float lx, float ly, float lz) {
        RopeEnd e = new RopeEnd(Kind.BODY);
        e.block = pb;
        e.lx = lx; e.ly = ly; e.lz = lz;
        e.x = pb.x(); e.y = pb.y(); e.z = pb.z();
        return e;
    }

    RopeEnd copy() {
        RopeEnd e = new RopeEnd(kind);
        e.x = x; e.y = y; e.z = z;
        e.player = player; e.since = since;
        e.block = block; e.lx = lx; e.ly = ly; e.lz = lz;
        return e;
    }

    boolean pinned() { return kind != Kind.FREE; }

    /** Стать свободным концом (игрок отпустил, физблок исчез). */
    void free() {
        kind = Kind.FREE;
        player = null;
        block = null;
        swing = false;
        hasPrev = false;
        vx = vy = vz = 0;
    }
}
