package dev.tearsmilk.alfheim;

import dev.tearsmilk.alfheim.block.BlockManager;
import dev.tearsmilk.alfheim.physics.PhysicsRuntime;
import dev.tearsmilk.alfheim.structure.StructureListener;
import dev.tearsmilk.alfheim.structure.StructureManager;
import dev.tearsmilk.alfheim.rope.RopeListener;
import dev.tearsmilk.alfheim.rope.RopeManager;
import dev.tearsmilk.alfheim.ragdoll.RagdollListener;
import dev.tearsmilk.alfheim.ragdoll.RagdollManager;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Alfheim — выжимка 26.3. Ядро: физика Jolt на BlockDisplay без ресурспака. */
public final class Alfheim extends JavaPlugin {
    private Settings settings;
    private PhysicsRuntime runtime;
    private BlockManager blocks;
    private StructureManager structures;
    private RopeManager ropes;
    private RagdollManager ragdolls;
    private BukkitTask task;
    private dev.tearsmilk.alfheim.dynamite.DynamiteManager dynamite;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        settings = Settings.load(getConfig());
        Wand.init(this);
        dynamite = new dev.tearsmilk.alfheim.dynamite.DynamiteManager(this);
        Bukkit.getPluginManager().registerEvents(dynamite, this);
        runtime = new PhysicsRuntime(this, settings);
        long t0 = System.nanoTime();
        if (runtime.init()) {
            getLogger().info("Jolt " + runtime.version() + " запущен за " + (System.nanoTime() - t0) / 1_000_000
                    + " мс, потоков " + runtime.threads() + "; самотест: " + runtime.selfTest());
        } else {
            getLogger().severe("Физика Jolt не запущена: " + runtime.error());
        }
        blocks = new BlockManager(this, runtime);
        blocks.cleanupStray();
        structures = new StructureManager(this, runtime, blocks);
        blocks.addModule(structures);
        Bukkit.getPluginManager().registerEvents(new StructureListener(structures, blocks), this);
        ropes = new RopeManager(this, runtime, blocks);
        blocks.addModule(ropes);
        Bukkit.getPluginManager().registerEvents(new RopeListener(ropes), this);
        ragdolls = new RagdollManager(this, runtime, blocks, getConfig());
        blocks.addModule(ragdolls);
        Bukkit.getPluginManager().registerEvents(new RagdollListener(this, ragdolls, blocks), this);
        // последним: при одинаковом приоритете (MONITOR выгрузки мира) модули убирают свои тела
        // раньше, чем PhysListener вернёт физблоки и удалит мир Jolt
        Bukkit.getPluginManager().registerEvents(new PhysListener(this, runtime, blocks), this);
        AlfheimCommand cmd = new AlfheimCommand(this);
        var pc = getCommand("alfheim");
        if (pc != null) { pc.setExecutor(cmd); pc.setTabCompleter(cmd); }
        task = Bukkit.getScheduler().runTaskTimer(this, () -> {
            try {
                blocks.tick();
            } catch (Throwable t) {
                getLogger().log(java.util.logging.Level.SEVERE, "ошибка тика физики", t);
            }
        }, 1L, 1L);
    }

    @Override
    public void onDisable() {
        if (task != null) task.cancel();
        if (dynamite != null) dynamite.shutdown();
        if (blocks != null) {
            try { blocks.shutdownModules(); } catch (Throwable t) { getLogger().warning("modules: " + t); }
            try { blocks.solidifyAll(); } catch (Throwable t) { getLogger().warning("solidify: " + t); }
        }
        if (runtime != null) runtime.shutdown();
    }

    void reloadSettings() {
        reloadConfig();
        if (dynamite != null) dynamite.reload();
        settings = Settings.load(getConfig());
        if (runtime != null) runtime.reconfigure(settings);
        if (ragdolls != null) ragdolls.reload(getConfig());
    }

    public PhysicsRuntime runtime() { return runtime; }
    public BlockManager blocks() { return blocks; }
    public dev.tearsmilk.alfheim.dynamite.DynamiteManager dynamite() { return dynamite; }
    public StructureManager structures() { return structures; }
    public RopeManager ropes() { return ropes; }
    public RagdollManager ragdolls() { return ragdolls; }
    public Settings settings() { return settings; }
}
