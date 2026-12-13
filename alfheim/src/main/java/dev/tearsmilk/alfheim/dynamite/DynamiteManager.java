package dev.tearsmilk.alfheim.dynamite;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.data.type.Candle;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Snowball;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Динамитные шашки. Сам снежок скрыт от игроков, вместо него летит связка из трёх горящих свечей
 * (BlockDisplay), крутится и искрит. При попадании — взрыв(ы) с источником-снежком, поэтому их видят
 * физика Alfheim (разлёт блоков) и плагины защиты.
 */
public final class DynamiteManager implements Listener {
    public static final String TAG = "alfheim_dynamite";
    private static final float SCALE = 1.6f;
    /** Центр связки свечей в координатах блока (свечи у дна, по центру). */
    private static final Vector3f PIVOT = new Vector3f(0.5f, 0.2f, 0.5f);

    private final JavaPlugin plugin;
    private final Map<UUID, Flight> flights = new HashMap<>();
    private BukkitTask task;
    private NamespacedKey recipeKey;

    private boolean enabled;
    private float power;
    private int count;
    private boolean fire;
    private boolean breakBlocks;
    private double speedMul;

    private static final class Flight {
        Snowball ball;
        BlockDisplay display;
        Vector3f axis;
        float angle;
        int age;
    }

    public DynamiteManager(JavaPlugin plugin) {
        this.plugin = plugin;
        DynamiteItem.init(plugin);
        reload();
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
    }

    public void reload() {
        ConfigurationSection c = plugin.getConfig().getConfigurationSection("dynamite");
        enabled = c == null || c.getBoolean("enabled", true);
        power = c == null ? 4f : (float) c.getDouble("power", 4.0);
        count = c == null ? 2 : Math.max(1, Math.min(8, c.getInt("explosions", 2)));
        fire = c != null && c.getBoolean("fire", false);
        breakBlocks = c == null || c.getBoolean("break-blocks", true);
        speedMul = c == null ? 1.0 : c.getDouble("throw-speed-mul", 1.0);
        boolean recipe = c == null || c.getBoolean("recipe", true);
        if (recipeKey == null) recipeKey = new NamespacedKey(plugin, "dynamite");
        Bukkit.removeRecipe(recipeKey);
        if (recipe) {
            ShapelessRecipe r = new ShapelessRecipe(recipeKey, DynamiteItem.create(2));
            r.addIngredient(2, Material.GUNPOWDER);
            r.addIngredient(Material.PAPER);
            r.addIngredient(Material.STRING);
            Bukkit.addRecipe(r);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLaunch(ProjectileLaunchEvent e) {
        if (!enabled || !(e.getEntity() instanceof Snowball ball) || !DynamiteItem.is(ball.getItem())) return;
        ball.addScoreboardTag(TAG);
        if (speedMul != 1.0) ball.setVelocity(ball.getVelocity().multiply(speedMul));
        for (Player p : ball.getWorld().getPlayers()) p.hideEntity(plugin, ball);
        Location at = ball.getLocation();
        Candle candle = (Candle) Material.RED_CANDLE.createBlockData();
        candle.setCandles(3);
        candle.setLit(true);
        BlockDisplay d = ball.getWorld().spawn(at, BlockDisplay.class, bd -> {
            bd.setBlock(candle);
            bd.setPersistent(false);
            bd.addScoreboardTag(TAG);
            bd.setTeleportDuration(1);
            bd.setInterpolationDelay(0);
            bd.setInterpolationDuration(1);
            bd.setBrightness(new org.bukkit.entity.Display.Brightness(15, 15));
            bd.setTransformation(transform(new Quaternionf()));
        });
        Flight f = new Flight();
        f.ball = ball;
        f.display = d;
        Vector v = ball.getVelocity();
        Vector3f dir = new Vector3f((float) v.getX(), (float) v.getY(), (float) v.getZ());
        Vector3f ax = new Vector3f(dir).cross(0, 1, 0);
        if (ax.lengthSquared() < 1e-6f) ax.set(1, 0, 0);
        f.axis = ax.normalize();
        flights.put(ball.getUniqueId(), f);
        ball.getWorld().playSound(at, Sound.ENTITY_TNT_PRIMED, SoundCategory.PLAYERS, 0.8f, 1.4f);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        for (Flight f : flights.values()) e.getPlayer().hideEntity(plugin, f.ball);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onHit(ProjectileHitEvent e) {
        if (!(e.getEntity() instanceof Snowball ball) || !ball.getScoreboardTags().contains(TAG)) return;
        Flight f = flights.remove(ball.getUniqueId());
        if (f != null && f.display != null) f.display.remove();
        if (e.getHitEntity() == null && e.getHitBlock() == null) return;
        Location at = ball.getLocation();
        if (e.getHitBlock() != null && e.getHitBlockFace() != null) {
            // точка чуть снаружи грани, чтобы взрыв не «застрял» в блоке
            at = at.add(e.getHitBlockFace().getDirection().multiply(0.2));
        }
        explode(at, ball);
        ball.remove();
    }

    private void explode(Location at, Entity source) {
        World w = at.getWorld();
        for (int i = 0; i < count; i++) w.createExplosion(source, at, power, fire, breakBlocks);
    }

    private void tick() {
        Iterator<Flight> it = flights.values().iterator();
        while (it.hasNext()) {
            Flight f = it.next();
            if (!f.ball.isValid() || f.display == null || !f.display.isValid() || ++f.age > 400) {
                if (f.display != null) f.display.remove();
                if (f.ball.isValid()) f.ball.remove();
                it.remove();
                continue;
            }
            Location at = f.ball.getLocation();
            f.display.teleport(at);
            f.angle += 0.45f;
            Quaternionf q = new Quaternionf().rotateAxis(f.angle, f.axis);
            f.display.setInterpolationDelay(0);
            f.display.setInterpolationDuration(1);
            f.display.setTransformation(transform(q));
            // искры фитилей и дым
            Vector3f tip = q.transform(new Vector3f(0, 0.5f * SCALE, 0));
            World w = at.getWorld();
            ThreadLocalRandom r = ThreadLocalRandom.current();
            w.spawnParticle(Particle.SMALL_FLAME, at.getX() + tip.x, at.getY() + tip.y, at.getZ() + tip.z, 2, 0.04, 0.04, 0.04, 0.01);
            if (r.nextInt(2) == 0) w.spawnParticle(Particle.SMOKE, at.getX() + tip.x, at.getY() + tip.y, at.getZ() + tip.z, 1, 0.02, 0.02, 0.02, 0.01);
            if (f.age % 6 == 0) w.playSound(at, Sound.BLOCK_FIRE_EXTINGUISH, SoundCategory.PLAYERS, 0.15f, 2.0f);
        }
    }

    private static Transformation transform(Quaternionf q) {
        Vector3f pivot = new Vector3f(PIVOT).mul(SCALE);
        Vector3f tr = q.transform(new Vector3f(pivot)).negate();
        return new Transformation(tr, new Quaternionf(q), new Vector3f(SCALE), new Quaternionf());
    }

    public void shutdown() {
        if (task != null) task.cancel();
        for (Flight f : flights.values()) {
            if (f.display != null) f.display.remove();
            if (f.ball.isValid()) f.ball.remove();
        }
        flights.clear();
        if (recipeKey != null) Bukkit.removeRecipe(recipeKey);
    }
}
