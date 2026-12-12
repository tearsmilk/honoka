package dev.tearsmilk.alfheim.physics;

import com.github.stephengold.joltjni.BoxShape;
import com.github.stephengold.joltjni.JobSystemThreadPool;
import com.github.stephengold.joltjni.Jolt;
import com.github.stephengold.joltjni.JoltPhysicsObject;
import com.github.stephengold.joltjni.TempAllocatorMalloc;
import dev.tearsmilk.alfheim.Settings;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.plugin.java.JavaPlugin;

/** Глобальное состояние Jolt: фабрика, аллокатор, пул задач, физ-миры по мирам Bukkit. */
public final class PhysicsRuntime {
    public static final String JOLT_VERSION = "8.0.0";
    private static boolean factoryReady;

    private final JavaPlugin plugin;
    private Settings cfg;
    private final Map<UUID, PhysicsWorld> worlds = new LinkedHashMap<>();
    private final Map<BlockData, float[]> shapeCache = new HashMap<>();
    private boolean ready;
    private String error = "";
    private String selfTest = "";
    private String version = "?";
    private Layers layers;
    private TempAllocatorMalloc temp;
    private JobSystemThreadPool jobs;
    private BoxShape unitBox;
    private BoxShape playerBox;
    private int threads;

    public PhysicsRuntime(JavaPlugin plugin, Settings cfg) {
        this.plugin = plugin;
        this.cfg = cfg;
    }

    public boolean init() {
        if (!JoltNatives.load(plugin, JOLT_VERSION)) {
            error = JoltNatives.error();
            return false;
        }
        try {
            if (!factoryReady) {
                JoltPhysicsObject.startCleaner();
                Jolt.registerDefaultAllocator();
                Jolt.installDefaultAssertCallback();
                Jolt.installDefaultTraceCallback();
                if (!Jolt.newFactory()) throw new IllegalStateException("Jolt.newFactory() вернул false");
                Jolt.registerTypes();
                factoryReady = true;
            }
            version = Jolt.versionString();
            layers = new Layers();
            temp = new TempAllocatorMalloc();
            int cores = Runtime.getRuntime().availableProcessors();
            threads = cfg.threads > 0 ? cfg.threads : Math.max(1, Math.min(4, cores / 2));
            jobs = new JobSystemThreadPool(2048, 8, threads);
            unitBox = new BoxShape(0.5f, 0.5f, 0.5f);
            playerBox = new BoxShape(0.35f, 0.9f, 0.35f);
            SelfTest.Outcome o = SelfTest.run(layers, temp, jobs);
            selfTest = o.report();
            if (!o.ok()) {
                error = "самотест физики провален: " + o.report();
                return false;
            }
            ready = true;
        } catch (Throwable t) {
            error = t.toString();
            ready = false;
        }
        return ready;
    }

    public void reconfigure(Settings cfg) {
        this.cfg = cfg;
        for (PhysicsWorld pw : worlds.values()) pw.applyGravity(cfg);
    }

    public Settings cfg() { return cfg; }

    public PhysicsWorld world(World w) {
        return worlds.computeIfAbsent(w.getUID(), id -> new PhysicsWorld(this, w, cfg));
    }

    public PhysicsWorld existing(World w) { return w == null ? null : worlds.get(w.getUID()); }

    public Collection<PhysicsWorld> worlds() { return worlds.values(); }

    public void removeWorld(World w) {
        PhysicsWorld pw = worlds.remove(w.getUID());
        if (pw != null) pw.destroy();
    }

    public void shutdown() {
        for (PhysicsWorld pw : worlds.values()) {
            try {
                pw.destroy();
            } catch (Throwable t) {
                warn("ошибка при остановке мира " + pw.world.getName() + ": " + t);
            }
        }
        worlds.clear();
        ready = false;
        if (jobs != null) { jobs.close(); jobs = null; }
        if (temp != null) { temp.close(); temp = null; }
    }

    public boolean ready() { return ready; }
    public String error() { return error; }
    public String selfTest() { return selfTest; }
    public String version() { return version; }
    public int threads() { return threads; }

    Layers layers() { return layers; }
    TempAllocatorMalloc temp() { return temp; }
    JobSystemThreadPool jobs() { return jobs; }
    public BoxShape unitBox() { return unitBox; }
    BoxShape playerBox() { return playerBox; }
    Map<BlockData, float[]> shapeCache() { return shapeCache; }

    void warn(String msg) { plugin.getLogger().warning("[Jolt] " + msg); }
}
