package dev.tearsmilk.alfheim.rope;

import org.bukkit.GameMode;
import org.bukkit.Input;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

/**
 * Игрок на верёвке (крюк-кошка): когда верёвка натянута, у скорости игрока убирается
 * составляющая «от опоры» и добавляется поправка натяжения — получается маятник.
 * W — раскачка, пробел (в воздухе) — прыжок с верёвки, shift — отпустить.
 */
final class RopeSwing {
    /** Высота хвата над ногами, блоков. */
    static final double GRIP = 1.8;

    private RopeSwing() {}

    /** @return true — игрок отпустил верёвку. */
    static boolean step(Rope r, int side, Player p, RopeSettings s, long tick) {
        RopeEnd e = r.end(side);
        Location l = p.getLocation();
        double fx = l.getX(), fy = l.getY(), fz = l.getZ();
        double vx, vy, vz;
        if (!e.hasPrev || sq(fx - e.ppx, fy - e.ppy, fz - e.ppz) > 16) {
            Vector v = p.getVelocity();
            vx = v.getX(); vy = v.getY(); vz = v.getZ();
        } else {
            vx = fx - e.ppx; vy = fy - e.ppy; vz = fz - e.ppz;
        }
        e.ppx = fx; e.ppy = fy; e.ppz = fz;
        e.hasPrev = true;
        if (p.getGameMode() == GameMode.SPECTATOR || p.isFlying() || p.isInsideVehicle()) return false;

        Input in = p.getCurrentInput();
        if (in.isSneak() && tick - e.since > 5) {
            p.playSound(l, Sound.ITEM_ARMOR_EQUIP_LEATHER, SoundCategory.PLAYERS, 0.6f, 0.8f);
            return true;
        }
        if (in.isJump() && !p.isOnGround() && tick - e.since > 5) {
            Vector v = new Vector(vx, vy, vz).multiply(1.25);
            v.setY(Math.max(v.getY(), 0) + 0.45);
            p.setVelocity(v);
            p.setFallDistance(0f);
            p.playSound(l, Sound.ENTITY_PLAYER_ATTACK_SWEEP, SoundCategory.PLAYERS, 0.6f, 1.4f);
            return true;
        }

        // предсказание следующего тика клиента: гравитация + сопротивление воздуха
        boolean air = !p.isOnGround();
        if (air) {
            vy = (vy - 0.08) * 0.98;
            if (in.isForward() && s.swingPump > 0) {
                double yaw = Math.toRadians(l.getYaw());
                vx += -Math.sin(yaw) * s.swingPump;
                vz += Math.cos(yaw) * s.swingPump;
            }
        }
        int nb = side == 0 ? r.pivotA : r.pivotB;
        double hx = fx, hy = fy + GRIP, hz = fz;
        double dx = r.x[nb] - hx, dy = r.y[nb] - hy, dz = r.z[nb] - hz;
        double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
        double err = r.tension(side, hx, hy, hz) - s.tautSlop;
        if (d < 1e-6 || err <= 0) return false;
        double nx = dx / d, ny = dy / d, nz = dz / d;
        double vn = vx * nx + vy * ny + vz * nz;
        double target = Math.min(s.maxCorrection / 20.0, err * s.stiffness);
        if (vn >= target) return false;
        double k = target - vn;
        vx += nx * k; vy += ny * k; vz += nz * k;
        double sp = Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (sp > 3.0) { vx *= 3.0 / sp; vy *= 3.0 / sp; vz *= 3.0 / sp; }
        p.setVelocity(new Vector(vx, vy, vz));
        p.setFallDistance(0f);
        return false;
    }

    private static double sq(double a, double b, double c) { return a * a + b * b + c * c; }
}
