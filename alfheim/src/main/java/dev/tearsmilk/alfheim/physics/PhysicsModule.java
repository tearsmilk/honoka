package dev.tearsmilk.alfheim.physics;

/** Модуль физики, который тикает вместе с BlockManager (до и после шага Jolt). */
public interface PhysicsModule {
    default void preStep(long tick) {}
    default void postStep(long tick) {}
    default void shutdown() {}
}
