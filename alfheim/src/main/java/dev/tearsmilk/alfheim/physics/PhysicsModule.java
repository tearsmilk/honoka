package dev.tearsmilk.alfheim.physics;

/** Модуль, встроенный в тик физики (верёвки, рэгдоллы, конструкции…). */
public interface PhysicsModule {
    /** Перед шагом Jolt: можно толкать тела. */
    default void preStep(long tick) {}

    /** После шага Jolt и рендера физблоков. */
    default void postStep(long tick) {}

    /** Выключение плагина (до остановки рантайма). */
    default void shutdown() {}
}
