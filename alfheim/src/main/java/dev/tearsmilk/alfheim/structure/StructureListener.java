package dev.tearsmilk.alfheim.structure;

import dev.tearsmilk.alfheim.Wand;
import dev.tearsmilk.alfheim.block.BlockManager;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;

/**
 * События структур. Приоритет NORMAL — раньше PhysListener (HIGH). Клики разведены через
 * {@link BlockManager#isBusy}: пока игрок держит объект другого модуля, структуры его клики не трогают.
 */
public final class StructureListener implements Listener {
    private final StructureManager sm;
    private final BlockManager bm;

    public StructureListener(StructureManager sm, BlockManager bm) {
        this.sm = sm;
        this.bm = bm;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        sm.onLogBroken(e.getPlayer(), e.getBlock());
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent e) {
        RigidStructure s = sm.byEntity(e.getRightClicked());
        if (s == null) return;
        Player p = e.getPlayer();
        if (busyElsewhere(p)) return; // клик обработает модуль, чей объект в руках
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (!p.hasPermission("alfheim.grab")) return;
        if (sm.held(p) == s) {
            if (!sm.justGrabbed(p)) sm.release(p);
        } else if (p.isSneaking() && p.getGameMode() != GameMode.ADVENTURE) {
            sm.solidify(s);
        } else {
            sm.grab(p, s);
        }
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onAttack(PrePlayerAttackEntityEvent e) {
        Player p = e.getPlayer();
        if (sm.isHolding(p)) {
            e.setCancelled(true);
            if (!sm.justGrabbed(p)) sm.throwHeld(p);
            return;
        }
        RigidStructure s = sm.byEntity(e.getAttacked());
        if (s == null || bm.isBusy(p)) return;
        e.setCancelled(true);
        if (!p.hasPermission("alfheim.grab")) return;
        if (sm.currentTick() - sm.lastHitTick(s) < 3) return;
        double mul = p.isSprinting() ? 1.6 : 1.0;
        if (Wand.is(p.getInventory().getItemInMainHand())) mul *= 2.5;
        sm.punch(p, s, e.getAttacked(), mul);
    }

    /** Держит ли игрок что-то в другом модуле (физблок, рэгдолл, верёвку…), а не структуру. */
    private boolean busyElsewhere(Player p) {
        return !sm.isHolding(p) && bm.isBusy(p);
    }

    @EventHandler(priority = EventPriority.NORMAL)
    public void onInteract(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        if (e.getHand() != EquipmentSlot.HAND || !sm.isHolding(p)) return;
        e.setCancelled(true);
        if (sm.justGrabbed(p)) return;
        Action a = e.getAction();
        if (a == Action.LEFT_CLICK_AIR || a == Action.LEFT_CLICK_BLOCK) sm.throwHeld(p);
        else if (a == Action.RIGHT_CLICK_AIR || a == Action.RIGHT_CLICK_BLOCK) sm.release(p);
    }

    @EventHandler
    public void onScroll(PlayerItemHeldEvent e) {
        Player p = e.getPlayer();
        if (!sm.isHolding(p)) return;
        int d = e.getNewSlot() - e.getPreviousSlot();
        if (d > 4) d -= 9;
        if (d < -4) d += 9;
        if (d == 0) return;
        e.setCancelled(true);
        sm.scroll(p, d > 0 ? -1 : 1);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        sm.removePlayer(e.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onChunkUnload(ChunkUnloadEvent e) {
        sm.solidifyChunk(e.getWorld(), e.getChunk().getX(), e.getChunk().getZ());
    }

    /**
     * MONITOR + ignoreCancelled: если выгрузку отменили, структуры остаются летать. Структуры возвращаются
     * в мир (solidify), а не удаляются; StructureManager.remove() не трогает тело, если PhysicsWorld уже снесён.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorldUnload(WorldUnloadEvent e) {
        sm.removeWorld(e.getWorld());
    }
}
