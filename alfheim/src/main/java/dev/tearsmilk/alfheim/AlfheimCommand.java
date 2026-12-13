package dev.tearsmilk.alfheim;

import dev.tearsmilk.alfheim.block.BlockManager;
import dev.tearsmilk.alfheim.block.PhysBlock;
import dev.tearsmilk.alfheim.physics.PhysicsRuntime;
import dev.tearsmilk.alfheim.physics.PhysicsWorld;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

public final class AlfheimCommand implements TabExecutor {
    private static final List<String> SUBS = List.of("spawn", "spawnat", "convert", "wand", "explode",
            "gravity", "solidify", "clear", "stats", "reload", "lift", "structures", "rope", "chain", "ropes", "ragdoll", "dynamite");
    private static final int MAX_SPAWN = 512;
    private final Alfheim plugin;

    AlfheimCommand(Alfheim plugin) { this.plugin = plugin; }

    private static void msg(CommandSender s, String text) {
        s.sendRichMessage("<gradient:#c7a6ff:#7fd8ff>Alfheim</gradient> <dark_gray>»</dark_gray> <gray>" + text);
    }

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        PhysicsRuntime rt = plugin.runtime();
        BlockManager bm = plugin.blocks();
        if (a.length == 0) {
            msg(s, "<white>" + plugin.getPluginMeta().getVersion() + "</white> — " + String.join(", ", SUBS));
            return true;
        }
        String sub = a[0].toLowerCase(Locale.ROOT);
        if (!sub.equals("stats") && !sub.equals("reload") && (rt == null || !rt.ready())) {
            msg(s, "<red>физика не запущена: " + (rt == null ? "?" : rt.error()));
            return true;
        }
        switch (sub) {
            case "spawn" -> {
                if (!(s instanceof Player p)) { msg(s, "только игрок (или spawnat)"); return true; }
                Material m = a.length > 1 ? Material.matchMaterial(a[1]) : Material.OAK_PLANKS;
                int n = a.length > 2 ? parseInt(a[2], 1) : 1;
                if (m == null || !m.isBlock()) { msg(s, "<red>нет такого блока"); return true; }
                Location eye = p.getEyeLocation();
                Vector at = eye.toVector().add(eye.getDirection().multiply(3));
                int made = spawnMany(bm, p.getWorld(), at.getX(), at.getY(), at.getZ(), m, n);
                msg(s, "создано физблоков: <white>" + made);
            }
            case "spawnat" -> {
                if (a.length < 5) { msg(s, "/alf spawnat <мир> <x> <y> <z> [блок] [кол-во]"); return true; }
                World w = Bukkit.getWorld(a[1]);
                if (w == null) { msg(s, "<red>нет мира"); return true; }
                Material m = a.length > 5 ? Material.matchMaterial(a[5]) : Material.OAK_PLANKS;
                int n = a.length > 6 ? parseInt(a[6], 1) : 1;
                if (m == null || !m.isBlock()) { msg(s, "<red>нет такого блока"); return true; }
                double x = parseDouble(a[2], Double.NaN), y = parseDouble(a[3], Double.NaN), z = parseDouble(a[4], Double.NaN);
                if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) { msg(s, "<red>координаты — конечные числа"); return true; }
                if (y < w.getMinHeight() || y > w.getMaxHeight() + 64 || !w.getWorldBorder().isInside(new Location(w, x, y, z))) {
                    msg(s, "<red>точка вне мира"); return true;
                }
                int made = spawnMany(bm, w, x, y, z, m, n);
                msg(s, "создано физблоков: <white>" + made);
            }
            case "convert" -> {
                if (!(s instanceof Player p)) { msg(s, "только игрок"); return true; }
                int r = Math.min(8, a.length > 1 ? parseInt(a[1], 2) : 2);
                Block c = p.getTargetBlockExact(32);
                if (c == null) { msg(s, "<red>смотри на блок"); return true; }
                int made = 0;
                List<Block> list = new ArrayList<>();
                for (int dx = -r; dx <= r; dx++) for (int dy = -r; dy <= r; dy++) for (int dz = -r; dz <= r; dz++) {
                    if (dx * dx + dy * dy + dz * dz <= r * r + r) list.add(c.getRelative(dx, dy, dz));
                }
                list.sort((x, y) -> Integer.compare(x.getY(), y.getY()));
                for (Block b : list) if (bm.convert(b, null, null) != null) made++;
                msg(s, "оживлено блоков: <white>" + made);
            }
            case "dynamite" -> {
                int n = a.length > 1 ? parseInt(a[1], 16) : 16;
                Player target = a.length > 2 ? Bukkit.getPlayerExact(a[2]) : (s instanceof Player pp ? pp : null);
                if (target == null) { msg(s, "<red>кому? /alf dynamite [кол-во] [игрок]"); return true; }
                int left = Math.max(1, Math.min(640, n));
                while (left > 0) { int k = Math.min(16, left); target.getInventory().addItem(dev.tearsmilk.alfheim.dynamite.DynamiteItem.create(k)); left -= k; }
                msg(s, "выдано шашек: <white>" + Math.max(1, Math.min(640, n)) + "</white> → " + target.getName());
            }
            case "wand" -> {
                if (!(s instanceof Player p)) { msg(s, "только игрок"); return true; }
                p.getInventory().addItem(Wand.create());
                msg(s, "держи посох");
            }
            case "explode" -> {
                if (!(s instanceof Player p)) { msg(s, "только игрок"); return true; }
                double pow = a.length > 1 ? parseDouble(a[1], 12) : 12;
                Block c = p.getTargetBlockExact(48);
                Location l = c != null ? c.getLocation().add(0.5, 1, 0.5) : p.getEyeLocation().add(p.getEyeLocation().getDirection().multiply(6));
                bm.blast(p.getWorld(), l.getX(), l.getY(), l.getZ(), Math.max(4, pow * 0.6), pow);
                p.getWorld().spawnParticle(org.bukkit.Particle.EXPLOSION_EMITTER, l, 1);
                p.getWorld().playSound(l, org.bukkit.Sound.ENTITY_GENERIC_EXPLODE, 1f, 1f);
            }
            case "gravity" -> {
                if (a.length < 2) { msg(s, "гравитация: <white>" + rt.cfg().gravity); return true; }
                float g = (float) parseDouble(a[1], rt.cfg().gravity);
                plugin.getConfig().set("physics.gravity", (double) g);
                plugin.saveConfig();
                rt.cfg().gravity = g;
                rt.reconfigure(rt.cfg());
                for (PhysBlock pb : bm.blocks()) bm.activate(pb);
                msg(s, "гравитация: <white>" + g);
            }
            case "solidify" -> { int n = bm.count(); bm.solidifyAll(); msg(s, "возвращено в мир: <white>" + n); }
            case "clear" -> { int n = bm.count(); bm.clear(); msg(s, "удалено: <white>" + n); }
            case "stats" -> {
                if (rt == null || !rt.ready()) { msg(s, "<red>физика не запущена: " + (rt == null ? "?" : rt.error())); return true; }
                msg(s, "Jolt <white>" + rt.version() + "</white>, потоков <white>" + rt.threads()
                        + "</white>, физблоков <white>" + bm.count() + "</white> (спят " + bm.sleeping() + ")");
                for (PhysicsWorld pw : rt.worlds()) {
                    msg(s, "  " + pw.world.getName() + ": тел " + pw.totalBodies() + ", активных " + pw.activeBodies()
                            + ", секций " + pw.collision.sectionCount() + " (сборок " + pw.collision.totalBuilds()
                            + "), игроков-коллайдеров " + pw.players.count()
                            + String.format(", шаг %.2f мс", pw.lastStepNanos() / 1e6));
                }
                msg(s, "самотест: " + rt.selfTest());
            }
            case "ragdoll" -> {
                if (!(s instanceof Player p)) { msg(s, "только игрок"); return true; }
                if (a.length > 1 && a[1].equalsIgnoreCase("clear")) { msg(s, "кукол убрано: <white>" + plugin.ragdolls().clear()); return true; }
                plugin.ragdolls().commandSpawn(p, a.length > 1 ? a[1] : null, t -> msg(s, t));
            }
            case "reload" -> { plugin.reloadSettings(); msg(s, "конфиг перечитан"); }
            case "lift" -> {
                if (!(s instanceof Player p)) { msg(s, "только игрок"); return true; }
                int r = a.length > 1 ? parseInt(a[1], 8) : 8;
                Block c = p.getTargetBlockExact(48);
                if (c == null) { msg(s, "<red>смотри на блок"); return true; }
                var st = plugin.structures().lift(c, r);
                if (st == null) msg(s, "<red>не вышло (лимит структур, нечего поднимать или нет места для тел)");
                else msg(s, "структура: <white>" + st.size() + "</white> блоков, масса <white>" + Math.round(st.mass()) + "</white>");
            }
            case "structures" -> {
                var sm = plugin.structures();
                String act = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
                if (act.equals("clear")) { int n = sm.count(); sm.clear(); msg(s, "структур удалено: <white>" + n); }
                else if (act.equals("solidify")) { int n = sm.count(); sm.solidifyAll(); msg(s, "структур возвращено: <white>" + n); }
                else msg(s, "структур <white>" + sm.count() + "</white>, блоков в них <white>" + sm.blockCount() + "</white> (structures clear|solidify)");
            }
            case "rope", "chain", "ropes" -> plugin.ropes().command(s, sub, a);
            default -> msg(s, "<red>неизвестно: " + sub);
        }
        return true;
    }

    private int spawnMany(BlockManager bm, World w, double x, double y, double z, Material m, int n) {
        int made = 0;
        // не больше свободного места и разумного предела за одну команду
        n = Math.max(0, Math.min(n, Math.min(MAX_SPAWN, plugin.runtime().cfg().maxBlocks - bm.count())));
        if (n == 0) return 0;
        ThreadLocalRandom r = ThreadLocalRandom.current();
        int side = (int) Math.ceil(Math.cbrt(n));
        for (int i = 0; i < n; i++) {
            int ix = i % side, iz = (i / side) % side, iy = i / (side * side);
            double ox = n == 1 ? 0 : (ix - side / 2.0) * 1.05 + r.nextDouble(-0.05, 0.05);
            double oz = n == 1 ? 0 : (iz - side / 2.0) * 1.05 + r.nextDouble(-0.05, 0.05);
            if (bm.spawn(w, x + ox, y + iy * 1.05, z + oz, m.createBlockData(), null, null) == null) break;
            made++;
        }
        return made;
    }

    private static int parseInt(String s, int d) { try { return Integer.parseInt(s); } catch (Exception e) { return d; } }
    private static double parseDouble(String s, double d) { try { return Double.parseDouble(s); } catch (Exception e) { return d; } }

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String label, String[] a) {
        if (a.length == 1) return SUBS.stream().filter(x -> x.startsWith(a[0].toLowerCase(Locale.ROOT))).toList();
        if (a.length == 2 && a[0].equalsIgnoreCase("ropes")) return plugin.ropes().tab(a);
        if (a.length == 2 && a[0].equalsIgnoreCase("ragdoll")) return null;
        if (a.length == 2 && a[0].equalsIgnoreCase("spawn")) {
            String pre = a[1].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (Material m : Material.values()) {
                if (m.isBlock() && !m.isLegacy() && m.name().toLowerCase(Locale.ROOT).startsWith(pre)) out.add(m.name().toLowerCase(Locale.ROOT));
                if (out.size() > 40) break;
            }
            return out;
        }
        return List.of();
    }
}
