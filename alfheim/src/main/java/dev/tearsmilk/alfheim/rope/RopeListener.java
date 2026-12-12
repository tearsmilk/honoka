package dev.tearsmilk.alfheim.rope;

import dev.tearsmilk.alfheim.block.PhysBlock;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/** Инструмент «Верёвка»/«Цепь»: якоря, натяжение, привязка к себе, снятие. */
public final class RopeListener implements Listener {
    private final RopeManager ropes;
    private final Map<UUID, Long> lastUse = new HashMap<>();

    public RopeListener(RopeManager ropes) { this.ropes = ropes; }

    private boolean debounce(Player p) {
        long t = ropes.tick();
        Long last = lastUse.get(p.getUniqueId());
        if (last != null && t - last < 4 && t >= last) return true;
        lastUse.put(p.getUniqueId(), t);
        return false;
    }

    private static void bar(Player p, String s) {
        p.sendActionBar(Component.text(s, NamedTextColor.GOLD));
    }

    // ------------------------------------------------------------ клики

    @EventHandler(priority = EventPriority.LOW)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        byte kind = RopeItem.kind(e.getItem());
        if (kind == 0) return;
        Action a = e.getAction();
        if (a != Action.RIGHT_CLICK_AIR && a != Action.RIGHT_CLICK_BLOCK) return;
        Player p = e.getPlayer();
        // клик по блоку, запрещённый защитой (WorldGuard и т.п.); в воздухе событие «отменено» всегда,
        // там смотрим только на запрет предмета
        if (a == Action.RIGHT_CLICK_BLOCK ? e.useInteractedBlock() == Event.Result.DENY
                : e.useItemInHand() == Event.Result.DENY) return;
        // держит физблок/куклу/структуру — клик достаётся тому модулю
        if (ropes.busyElsewhere(p)) return;
        e.setUseItemInHand(Event.Result.DENY);
        e.setUseInteractedBlock(Event.Result.DENY);
        e.setCancelled(true);
        if (debounce(p)) return;
        boolean chain = kind == RopeItem.CHAIN;
        if (p.isSneaking()) { sneakClick(p); return; }
        if (a == Action.RIGHT_CLICK_BLOCK && e.getClickedBlock() != null) {
            target(p, pointEnd(e), chain, e.getClickedBlock().getLocation().add(0.5, 0.5, 0.5));
            return;
        }
        // воздух
        RopeManager.Pending pd = ropes.pending(p);
        if (pd != null) {
            attachSelf(p, pd);
            return;
        }
        Rope r = ropes.nearestOnRay(p, 1.2);
        if (r != null && (!r.a.pinned() || !r.b.pinned())) {
            RopeEnd end = !r.b.pinned() ? r.b : r.a;
            if ((end == r.a ? r.b : r.a).kind == RopeEnd.Kind.BODY && !p.hasPermission("alfheim.grab")) {
                bar(p, "Нет права таскать физблоки");
                return;
            }
            RopeEnd self = RopeEnd.player(p.getUniqueId(), ropes.tick());
            end.kind = RopeEnd.Kind.PLAYER;
            end.player = self.player;
            end.since = self.since;
            end.swing = (end == r.a ? r.b : r.a).kind == RopeEnd.Kind.POINT;
            end.hasPrev = false;
            r.asleep = false;
            p.playSound(p.getLocation(), Sound.ITEM_ARMOR_EQUIP_LEATHER, SoundCategory.PLAYERS, 0.8f, 1.2f);
            bar(p, "Схватил конец · W — раскачка · колесо — длина · пробел/shift — отпустить");
            return;
        }
        bar(p, "ПКМ по блоку или физблоку — поставить конец");
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent e) {
        Player p = e.getPlayer();
        byte kind = RopeItem.kind(e.getHand() == EquipmentSlot.HAND ? p.getInventory().getItemInMainHand()
                : p.getInventory().getItemInOffHand());
        if (kind == 0) return;
        // держит что-то в другом модуле — не отменяем, клик обработает он
        if (ropes.busyElsewhere(p)) return;
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (debounce(p)) return;
        if (p.isSneaking()) { sneakClick(p); return; }
        PhysBlock pb = ropes.blocks().byEntity(e.getRightClicked());
        if (pb == null || !pb.alive()) { bar(p, "К этому привязать нельзя"); return; }
        if (!p.hasPermission("alfheim.grab")) { bar(p, "Нет права привязывать физблоки"); return; }
        Location eye = p.getEyeLocation();
        BoundingBox bb = new BoundingBox(pb.x() - 0.5, pb.y() - 0.5, pb.z() - 0.5, pb.x() + 0.5, pb.y() + 0.5, pb.z() + 0.5);
        RayTraceResult hit = bb.rayTrace(eye.toVector(), eye.getDirection(), 8.0);
        Vector point = hit != null ? hit.getHitPosition() : new Vector(pb.x(), pb.y() + 0.5, pb.z());
        target(p, ropes.bodyEnd(pb, point), kind == RopeItem.CHAIN, new Location(pb.world(), pb.x(), pb.y(), pb.z()));
    }

    /** Конец на грани блока: точка клика, чуть вынесенная наружу по нормали грани. */
    private RopeEnd pointEnd(PlayerInteractEvent e) {
        Block b = e.getClickedBlock();
        BlockFace f = e.getBlockFace();
        Location ip = e.getInteractionPoint();
        double x, y, z;
        if (ip != null) { x = ip.getX(); y = ip.getY(); z = ip.getZ(); }
        else {
            x = b.getX() + 0.5 + f.getModX() * 0.5;
            y = b.getY() + 0.5 + f.getModY() * 0.5;
            z = b.getZ() + 0.5 + f.getModZ() * 0.5;
        }
        double off = ropes.cfg().radius + 0.03;
        return RopeEnd.point(x + f.getModX() * off, y + f.getModY() * off, z + f.getModZ() * off,
                b.getX(), b.getY(), b.getZ(), RopeManager.hasAnchor(b, true));
    }

    private void target(Player p, RopeEnd end, boolean chain, Location fx) {
        RopeManager.Pending pd = ropes.pending(p);
        if (pd == null || !pd.world.equals(p.getWorld())) {
            ropes.setPending(p, end, chain);
            p.playSound(fx, chain ? Sound.BLOCK_CHAIN_PLACE : Sound.ITEM_LEAD_TIED, SoundCategory.PLAYERS, 0.8f, 1.2f);
            bar(p, "Первый конец закреплён · ПКМ по второму блоку/физблоку или в воздух — к себе");
            return;
        }
        if (pd.end.kind == RopeEnd.Kind.BODY && end.kind == RopeEnd.Kind.BODY && pd.end.block == end.block) {
            bar(p, "Это тот же физблок");
            return;
        }
        if (!pendingValid(pd)) {
            ropes.clearPending(p);
            bar(p, "Первый конец исчез — начни заново");
            return;
        }
        ropes.refreshEnd(pd.end);
        double d = dist(pd.end, end);
        if (d > ropes.cfg().maxLength) { bar(p, "Слишком далеко (макс. " + (int) ropes.cfg().maxLength + ")"); return; }
        ropes.clearPending(p);
        Rope r = ropes.create(p.getWorld(), pd.chain, pd.end, end, Math.max(1.0, d * ropes.cfg().slack));
        if (r == null) { bar(p, "Слишком много верёвок"); return; }
        r.owner = p.getUniqueId();
        p.playSound(fx, pd.chain ? Sound.BLOCK_CHAIN_PLACE : Sound.ITEM_LEAD_TIED, SoundCategory.PLAYERS, 1f, 0.9f);
        bar(p, (pd.chain ? "Цепь" : "Верёвка") + " натянута · " + String.format("%.1f", r.length()) + " бл.");
    }

    private void attachSelf(Player p, RopeManager.Pending pd) {
        if (!pd.world.equals(p.getWorld())) { ropes.clearPending(p); return; }
        if (!pendingValid(pd)) {
            ropes.clearPending(p);
            bar(p, "Первый конец исчез — начни заново");
            return;
        }
        ropes.refreshEnd(pd.end);
        RopeEnd self = RopeEnd.player(p.getUniqueId(), ropes.tick());
        self.swing = pd.end.kind == RopeEnd.Kind.POINT;
        Location l = p.getLocation();
        self.x = l.getX(); self.y = l.getY() + (self.swing ? RopeSwing.GRIP : 1.0); self.z = l.getZ();
        double d = dist(pd.end, self);
        if (d > ropes.cfg().maxLength) { bar(p, "Слишком далеко (макс. " + (int) ropes.cfg().maxLength + ")"); return; }
        ropes.clearPending(p);
        Rope r = ropes.create(p.getWorld(), pd.chain, pd.end, self, Math.max(1.0, d));
        if (r == null) { bar(p, "Слишком много верёвок"); return; }
        r.owner = p.getUniqueId();
        p.playSound(l, Sound.ITEM_ARMOR_EQUIP_LEATHER, SoundCategory.PLAYERS, 0.8f, 1.2f);
        bar(p, self.swing ? "На верёвке · W — раскачка · колесо — длина · пробел — прыжок · shift — отпустить"
                : "Тащишь физблок · колесо — длина · shift+ПКМ — снять");
    }

    private void sneakClick(Player p) {
        if (ropes.clearPending(p) != null) { bar(p, "Конец сброшен"); return; }
        Rope r = ropes.nearestOnRay(p, 1.5);
        if (r == null) {
            Object[] at = ropes.attached(p);
            if (at != null) r = (Rope) at[0];
        }
        if (r == null) { bar(p, "Рядом нет верёвок"); return; }
        if (r.owner != null && !r.owner.equals(p.getUniqueId()) && !p.hasPermission("alfheim.admin")) {
            bar(p, "Это чужая верёвка");
            return;
        }
        Location m = new Location(r.world, r.x[r.n / 2], r.y[r.n / 2], r.z[r.n / 2]);
        p.playSound(m, r.chain ? Sound.BLOCK_CHAIN_BREAK : Sound.ITEM_LEAD_UNTIED, SoundCategory.PLAYERS, 1f, 1f);
        ropes.remove(r);
        bar(p, r.chain ? "Цепь снята" : "Верёвка снята");
    }

    /** Первый конец ещё существует: физблок жив, блок-якорь на месте. */
    private static boolean pendingValid(RopeManager.Pending pd) {
        RopeEnd e = pd.end;
        if (e.kind == RopeEnd.Kind.BODY) return e.block != null && e.block.alive();
        if (e.kind == RopeEnd.Kind.POINT && e.anchored && pd.world.isChunkLoaded(e.bx >> 4, e.bz >> 4)) {
            return RopeManager.hasAnchor(pd.world.getBlockAt(e.bx, e.by, e.bz), e.needSolid);
        }
        return true;
    }

    private static double dist(RopeEnd a, RopeEnd b) {
        double dx = a.x - b.x, dy = a.y - b.y, dz = a.z - b.z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    // ------------------------------------------------------------ колесо = длина

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onScroll(PlayerItemHeldEvent e) {
        Player p = e.getPlayer();
        if (RopeItem.kind(p.getInventory().getItem(e.getPreviousSlot())) == 0) return;
        Object[] at = ropes.attached(p);
        if (at == null || ropes.busyElsewhere(p)) return;
        int d = e.getNewSlot() - e.getPreviousSlot();
        if (d > 4) d -= 9;
        if (d < -4) d += 9;
        if (d == 0) return;
        e.setCancelled(true);
        Rope r = (Rope) at[0];
        double len = r.length() + (d > 0 ? 1 : -1) * ropes.cfg().reelStep;
        len = Math.max(Math.max(1.0, r.n * 0.15), Math.min(Math.min(ropes.cfg().maxLength, r.n * 2.0), len));
        r.setLength(len);
        r.asleep = false;
        p.sendActionBar(Component.text(String.format("Длина: %.1f бл.", len), NamedTextColor.GOLD));
        p.playSound(p.getLocation(), Sound.BLOCK_WOOL_STEP, SoundCategory.PLAYERS, 0.5f, d > 0 ? 0.8f : 1.3f);
    }

    // ------------------------------------------------------------ игрок ушёл

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        ropes.removePlayer(e.getPlayer().getUniqueId());
        lastUse.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) { ropes.removePlayer(e.getPlayer().getUniqueId()); }

    @EventHandler
    public void onWorld(PlayerChangedWorldEvent e) { ropes.removePlayer(e.getPlayer().getUniqueId()); }

    /** Выгрузка мира: верёвки и коллайдер мира не должны держать его в памяти. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorldUnload(WorldUnloadEvent e) { ropes.removeWorld(e.getWorld()); }
}
