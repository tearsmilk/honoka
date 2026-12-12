package dev.tearsmilk.alfheim.ragdoll;

import dev.tearsmilk.alfheim.block.BlockManager;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import org.bukkit.Bukkit;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;

/** События рэгдоллов: смерть → кукла, захват/бросок/удар по частям, выгрузка чанков/миров. */
public final class RagdollListener implements Listener {
    private final JavaPlugin plugin;
    private final RagdollManager dolls;
    private final BlockManager blocks;

    public RagdollListener(JavaPlugin plugin, RagdollManager dolls, BlockManager blocks) {
        this.plugin = plugin;
        this.dolls = dolls;
        this.blocks = blocks;
    }

    // ------------------------------------------------------------ смерть

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent e) {
        RagdollSettings s = dolls.settings();
        if (!s.onDeath) return;
        LivingEntity le = e.getEntity();
        boolean player = le instanceof Player;
        if (player ? !s.players : !s.mobs) return;
        if (!RagdollManager.supportsMob(le)) return;
        RagdollManager.Doll d = dolls.spawnFromDeath(le, e.getDamageSource());
        if (d == null || player || !s.hideMobBody) return;
        // ванильное «падение набок» не показываем: тело моба убираем, дроп и опыт уже выпали
        le.setInvisible(true);
        Bukkit.getScheduler().runTask(plugin, le::remove);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (p.isOnline()) dolls.prefetch(p.getPlayerProfile());
        }, 40L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) { dolls.removePlayer(e.getPlayer().getUniqueId()); }

    // ------------------------------------------------------------ захват

    @EventHandler(priority = EventPriority.LOW)
    public void onInteractEntity(PlayerInteractEntityEvent e) {
        Player p = e.getPlayer();
        if (dolls.isHolding(p)) {
            e.setCancelled(true);
            if (e.getHand() == EquipmentSlot.HAND && !dolls.justGrabbed(p)) dolls.release(p);
            return;
        }
        RagdollManager.Hit h = dolls.hit(e.getRightClicked());
        if (h == null) return;
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND || blocks.isHolding(p)) return;
        if (!p.hasPermission("alfheim.grab")) return;
        dolls.grab(p, h);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onAttack(PrePlayerAttackEntityEvent e) {
        Player p = e.getPlayer();
        if (dolls.isHolding(p)) {
            e.setCancelled(true);
            if (!dolls.justGrabbed(p)) dolls.throwHeld(p);
            return;
        }
        RagdollManager.Hit h = dolls.hit(e.getAttacked());
        if (h == null || blocks.isHolding(p)) return; // с физблоком в руках — бросок блока (PhysListener)
        e.setCancelled(true);
        if (!p.hasPermission("alfheim.grab")) return;
        dolls.punch(p, h, p.isSprinting() ? 1.6 : 1.0);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onInteract(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        if (e.getHand() != EquipmentSlot.HAND || !dolls.isHolding(p)) return;
        e.setCancelled(true);
        if (dolls.justGrabbed(p)) return;
        Action a = e.getAction();
        if (a == Action.LEFT_CLICK_AIR || a == Action.LEFT_CLICK_BLOCK) dolls.throwHeld(p);
        else if (a == Action.RIGHT_CLICK_AIR || a == Action.RIGHT_CLICK_BLOCK) dolls.release(p);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onScroll(PlayerItemHeldEvent e) {
        Player p = e.getPlayer();
        if (!dolls.isHolding(p)) return;
        int d = e.getNewSlot() - e.getPreviousSlot();
        if (d > 4) d -= 9;
        if (d < -4) d += 9;
        if (d == 0) return;
        e.setCancelled(true);
        dolls.scroll(p, d > 0 ? -1 : 1);
    }

    // ------------------------------------------------------------ чанки / миры

    @EventHandler
    public void onChunkUnload(ChunkUnloadEvent e) {
        dolls.removeChunk(e.getWorld(), e.getChunk().getX(), e.getChunk().getZ());
    }

    /** До PhysListener (NORMAL), который уничтожает физ-мир. */
    @EventHandler(priority = EventPriority.LOW)
    public void onWorldUnload(WorldUnloadEvent e) { dolls.removeWorld(e.getWorld()); }
}
