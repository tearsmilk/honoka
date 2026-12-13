package dev.tearsmilk.alfheim;

import dev.tearsmilk.alfheim.block.BlockManager;
import dev.tearsmilk.alfheim.block.PhysBlock;
import dev.tearsmilk.alfheim.physics.PhysicsRuntime;
import dev.tearsmilk.alfheim.physics.PhysicsWorld;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Explosive;
import org.bukkit.ExplosionResult;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.util.Vector;

public final class PhysListener implements Listener {
    private final Alfheim plugin;
    private final PhysicsRuntime rt;
    private final BlockManager blocks;

    /** Тик последнего удара по физблоку — чтобы следом идущий LEFT_CLICK_AIR не дал ударную волну. */
    private final Map<UUID, Long> lastAttack = new HashMap<>();

    PhysListener(Alfheim plugin, PhysicsRuntime rt, BlockManager blocks) {
        this.plugin = plugin;
        this.rt = rt;
        this.blocks = blocks;
    }

    // ------------------------------------------------------------ взаимодействие

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent e) {
        PhysBlock pb = blocks.byEntity(e.getRightClicked());
        if (pb == null) return;
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return;
        Player p = e.getPlayer();
        if (!p.hasPermission("alfheim.grab")) return;
        if (blocks.held(p) == pb) {
            if (!blocks.justGrabbed(p)) blocks.release(p);
        } else if (p.isSneaking() && (p.hasPermission("alfheim.admin") || p.getGameMode() == org.bukkit.GameMode.CREATIVE)) {
            // поставить обратно: только админ или креатив (иначе — обход защиты и «недобываемые» блоки)
            blocks.solidifyBy(p, pb);
        } else if (!blocks.isHolding(p) && blocks.isBusy(p)) {
            // держит рэгдолл/структуру/верёвку — второй захват не даём
        } else {
            blocks.grab(p, pb);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onAttack(PrePlayerAttackEntityEvent e) {
        PhysBlock pb = blocks.byEntity(e.getAttacked());
        Player p = e.getPlayer();
        if (blocks.isHolding(p)) {
            e.setCancelled(true);
            if (!blocks.justGrabbed(p)) blocks.throwHeld(p);
            return;
        }
        if (pb == null) return;
        e.setCancelled(true);
        lastAttack.put(p.getUniqueId(), blocks.currentTick());
        if (!p.hasPermission("alfheim.grab")) return;
        if (blocks.currentTick() - pb.lastHitTick() < 3) return;
        double mul = p.isSprinting() ? 1.6 : 1.0;
        if (Wand.is(p.getInventory().getItemInMainHand())) mul *= 2.5;
        blocks.punch(p, pb, mul);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        if (e.getHand() != EquipmentSlot.HAND) return;
        Action a = e.getAction();
        if (blocks.isHolding(p)) {
            if (blocks.justGrabbed(p)) { e.setCancelled(true); return; }
            if (a == Action.LEFT_CLICK_AIR || a == Action.LEFT_CLICK_BLOCK) {
                e.setCancelled(true);
                blocks.throwHeld(p);
            } else if (a == Action.RIGHT_CLICK_AIR || a == Action.RIGHT_CLICK_BLOCK) {
                e.setCancelled(true);
                blocks.release(p);
            }
            return;
        }
        if (!Wand.is(e.getItem()) || !p.hasPermission("alfheim.admin")) return;
        // клик уже использован другим обработчиком (бросок куклы/структуры) или запрещён защитой.
        // Клики в воздух приходят с useInteractedBlock=DENY, поэтому для них смотрим только useItemInHand.
        if (e.useItemInHand() == Event.Result.DENY) return;
        if ((a == Action.LEFT_CLICK_BLOCK || a == Action.RIGHT_CLICK_BLOCK) && e.useInteractedBlock() == Event.Result.DENY) return;
        // держит что-то в другом модуле — посох молчит
        if (blocks.isBusy(p)) return;
        // взмах руки после удара по сущности — не волна
        Long la = lastAttack.get(p.getUniqueId());
        if (la != null && blocks.currentTick() - la <= 1) return;
        e.setCancelled(true);
        if (a == Action.RIGHT_CLICK_BLOCK && e.getClickedBlock() != null) {
            Block b = e.getClickedBlock();
            if (p.isSneaking()) {
                int n = 0;
                for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
                    if (blocks.convert(b.getRelative(dx, dy, dz), new Vector(0, 2, 0), null) != null) n++;
                }
                p.sendActionBar(net.kyori.adventure.text.Component.text("✦ оживлено блоков: " + n));
            } else {
                PhysBlock pb = blocks.convert(b, new Vector(0, 3, 0), null);
                if (pb != null) blocks.grab(p, pb);
            }
        } else if (a == Action.LEFT_CLICK_AIR || a == Action.LEFT_CLICK_BLOCK) {
            // ударная волна взглядом
            Location eye = p.getEyeLocation();
            Vector at = eye.toVector().add(eye.getDirection().multiply(4));
            blocks.blast(p.getWorld(), at.getX(), at.getY(), at.getZ(), 5, 10);
            p.getWorld().spawnParticle(org.bukkit.Particle.SONIC_BOOM, at.getX(), at.getY(), at.getZ(), 1);
            p.getWorld().playSound(eye, org.bukkit.Sound.ENTITY_WARDEN_SONIC_BOOM, 0.5f, 1.6f);
        }
    }

    @EventHandler
    public void onScroll(PlayerItemHeldEvent e) {
        Player p = e.getPlayer();
        if (!blocks.isHolding(p)) return;
        int prev = e.getPreviousSlot(), next = e.getNewSlot();
        int d = next - prev;
        if (d > 4) d -= 9;
        if (d < -4) d += 9;
        if (d == 0) return;
        e.setCancelled(true);
        blocks.scroll(p, d > 0 ? -1 : 1);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        blocks.removePlayer(e.getPlayer().getUniqueId());
        lastAttack.remove(e.getPlayer().getUniqueId());
    }

    // ------------------------------------------------------------ взрывы
    //
    // Конвертация — на MONITOR и только если взрыв не отменён: защита/регенерация/логгеры на
    // HIGHEST уже отработали, blockList окончательный. Список НЕ меняем (на MONITOR нельзя):
    // convert() сам ставит AIR, а ваниль после события пропускает воздух (ни дропа, ни
    // повторного разрушения). Логгеры видят полный список взорванных блоков.

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        explode(e.getLocation(), e.blockList(), power(e.getEntity()), e.getExplosionResult());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        // кровать/якорь возрождения — сила 5
        explode(e.getBlock().getLocation().add(0.5, 0.5, 0.5), e.blockList(), 5.0, e.getExplosionResult());
    }

    /** Сила (радиус) настоящего взрыва: TNT 4, крипер 3/6, гаст 1, заряд ветра ~1.2. */
    private static double power(Entity en) {
        if (en instanceof Creeper cr) return Math.max(1, cr.getExplosionRadius()) * (cr.isPowered() ? 2.0 : 1.0);
        if (en instanceof Explosive ex) return Math.max(0.5, ex.getYield());
        return 4.0;
    }

    private void explode(Location c, List<Block> list, double power, ExplosionResult result) {
        if (!rt.ready()) return;
        Settings s = rt.cfg();
        double k = Math.min(2.0, power / 4.0); // относительно TNT
        double radius = Math.max(1.5, power * s.explosionPushMul);
        blocks.blast(c.getWorld(), c.getX(), c.getY(), c.getZ(), radius, 18 * s.explosionPower * k);
        PhysicsWorld pw = rt.world(c.getWorld());
        if (pw == null) return;
        for (Block b : list) pw.collision.markDirtyBlock(b.getX(), b.getY(), b.getZ());
        // заряд ветра (TRIGGER_BLOCK) и KEEP блоки не ломают — ничего не оживляем
        if (result != ExplosionResult.DESTROY && result != ExplosionResult.DESTROY_WITH_DECAY) return;
        if (!s.explosions || s.explosionMaxBlocks <= 0 || list.isEmpty()) return;
        List<Block> pick = new ArrayList<>(list);
        Collections.shuffle(pick);
        int n = 0;
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (Block b : pick) {
            if (n >= s.explosionMaxBlocks) break;
            Material m = b.getType();
            if (m == Material.TNT || !m.isSolid()) continue;
            double dx = b.getX() + 0.5 - c.getX(), dy = b.getY() + 0.5 - c.getY(), dz = b.getZ() + 0.5 - c.getZ();
            double d = Math.sqrt(dx * dx + dy * dy + dz * dz) + 0.3;
            double sp = 16.0 * s.explosionPower * Math.sqrt(k) / Math.sqrt(d);
            Vector v = new Vector(dx / d * sp, dy / d * sp + 6 + r.nextDouble(4), dz / d * sp);
            Vector w = new Vector(r.nextGaussian() * 8, r.nextGaussian() * 8, r.nextGaussian() * 8);
            if (blocks.convert(b, v, w) != null) n++;
        }
    }

    // ------------------------------------------------------------ изменения мира

    private void dirty(Block b) {
        PhysicsWorld pw = rt.existing(b.getWorld());
        if (pw != null) pw.collision.markDirtyBlock(b.getX(), b.getY(), b.getZ());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) { dirty(e.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) { dirty(e.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) { dirty(e.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFade(BlockFadeEvent e) { dirty(e.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onForm(BlockFormEvent e) { dirty(e.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFlow(BlockFromToEvent e) { dirty(e.getToBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDecay(LeavesDecayEvent e) { dirty(e.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChange(EntityChangeBlockEvent e) { dirty(e.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonOut(BlockPistonExtendEvent e) {
        dirty(e.getBlock());
        for (Block b : e.getBlocks()) { dirty(b); dirty(b.getRelative(e.getDirection())); }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonIn(BlockPistonRetractEvent e) {
        dirty(e.getBlock());
        dirty(e.getBlock().getRelative(e.getDirection()));
        for (Block b : e.getBlocks()) { dirty(b); dirty(b.getRelative(e.getDirection())); }
    }

    // ------------------------------------------------------------ чанки / миры

    @EventHandler
    public void onChunkUnload(ChunkUnloadEvent e) {
        blocks.solidifyChunk(e.getWorld(), e.getChunk().getX(), e.getChunk().getZ());
        PhysicsWorld pw = rt.existing(e.getWorld());
        if (pw != null) pw.collision.dropChunk(e.getChunk().getX(), e.getChunk().getZ());
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent e) {
        PhysicsWorld pw = rt.existing(e.getWorld());
        if (pw != null) pw.collision.chunkLoaded(e.getChunk().getX(), e.getChunk().getZ());
    }

    /**
     * MONITOR и только если выгрузку не отменили: чанки ещё загружены — физблоки возвращаются
     * в мир настоящими блоками, затем удаляется мир Jolt. PhysListener регистрируется последним
     * (см. Alfheim#onEnable), поэтому на MONITOR куклы/структуры успевают убраться раньше.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorldUnload(WorldUnloadEvent e) {
        blocks.solidifyWorld(e.getWorld());
        rt.removeWorld(e.getWorld());
    }
}
