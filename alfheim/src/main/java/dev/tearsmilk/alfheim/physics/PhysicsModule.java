package dev.tearsmilk.alfheim.physics;

/**
 * Модуль поверх физического ядра (рэгдоллы, верёвки, конструкции…).
 * Регистрируется через {@code BlockManager.addModule}; вызывается каждый тик из того же цикла, что и физблоки:
 * {@link #preStep} — до шага Jolt (сила/скорости, require коллизии мира), {@link #postStep} — после шага (чтение, рендер).
 */
public interface PhysicsModule {
    default void preStep(long tick) {}

    default void postStep(long tick) {}

    default void shutdown() {}
}
