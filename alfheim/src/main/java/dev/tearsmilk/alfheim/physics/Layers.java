package dev.tearsmilk.alfheim.physics;

import com.github.stephengold.joltjni.BroadPhaseLayerInterfaceTable;
import com.github.stephengold.joltjni.ObjectLayerPairFilterTable;
import com.github.stephengold.joltjni.ObjectVsBroadPhaseLayerFilterTable;
import com.github.stephengold.joltjni.PhysicsSystem;

/**
 * Слои объектов.
 * STATIC — меш мира, MOVING — обычные тела, PUSHABLE — тела, которые толкают игроки,
 * PLAYER — кинематические коллайдеры игроков (сталкиваются только с PUSHABLE).
 */
public final class Layers {
    public static final int STATIC = 0;
    public static final int MOVING = 1;
    public static final int PUSHABLE = 2;
    public static final int PLAYER = 3;
    public static final int COUNT = 4;

    static final int BP_STATIC = 0;
    static final int BP_MOVING = 1;
    static final int BP_COUNT = 2;

    final ObjectLayerPairFilterTable pairs;
    final BroadPhaseLayerInterfaceTable bpInterface;
    final ObjectVsBroadPhaseLayerFilterTable objVsBp;

    Layers() {
        pairs = new ObjectLayerPairFilterTable(COUNT);
        pairs.enableCollision(MOVING, STATIC);
        pairs.enableCollision(MOVING, MOVING);
        pairs.enableCollision(MOVING, PUSHABLE);
        pairs.enableCollision(PUSHABLE, STATIC);
        pairs.enableCollision(PUSHABLE, PUSHABLE);
        pairs.enableCollision(PLAYER, PUSHABLE);
        pairs.disableCollision(STATIC, STATIC);
        pairs.disableCollision(PLAYER, STATIC);
        pairs.disableCollision(PLAYER, MOVING);
        pairs.disableCollision(PLAYER, PLAYER);

        bpInterface = new BroadPhaseLayerInterfaceTable(COUNT, BP_COUNT);
        bpInterface.mapObjectToBroadPhaseLayer(STATIC, BP_STATIC);
        bpInterface.mapObjectToBroadPhaseLayer(MOVING, BP_MOVING);
        bpInterface.mapObjectToBroadPhaseLayer(PUSHABLE, BP_MOVING);
        bpInterface.mapObjectToBroadPhaseLayer(PLAYER, BP_MOVING);

        objVsBp = new ObjectVsBroadPhaseLayerFilterTable(bpInterface, BP_COUNT, pairs, COUNT);
    }

    PhysicsSystem newSystem(int maxBodies, int maxPairs, int maxContacts) {
        PhysicsSystem sys = new PhysicsSystem();
        sys.init(maxBodies, 0, maxPairs, maxContacts, bpInterface, objVsBp, pairs);
        return sys;
    }
}
