package dev.tearsmilk.alfheim.rope;

import dev.tearsmilk.alfheim.physics.PhysicsWorld;
import org.bukkit.World;
import org.bukkit.entity.BlockDisplay;

/**
 * Одна верёвка/цепь: узлы Верле, два конца, картинка из BlockDisplay.
 * Решатель — подшаги, затухание, N итераций ограничений длины, закреплённые концы, коллизия с миром.
 */
final class Rope {
    final int id;
    final World world;
    final boolean chain;
    final int n;
    double segLen;
    final double[] x, y, z, px, py, pz;
    final RopeEnd a, b;

    /** Владелец (кто натянул) — снять чужую верёвку может только он или админ. */
    java.util.UUID owner;
    /** Картинка грубее решателя: один BlockDisplay на {@code stride} сегментов, всего {@code m}. */
    final int stride, m;
    BlockDisplay[] displays;
    final double[] sentX, sentY, sentZ, sentDx, sentDy, sentDz;

    /** Суммарное растяжение сегментов после прошлого шага. */
    double stretch;
    /** Узлы, касавшиеся мира на прошлом шаге. */
    final boolean[] contact;
    /**
     * «Натянутый путь»: конец A → узлы в контакте с миром → конец B (хорды). Для провисшей верёвки он короче
     * длины, для натянутой (в т.ч. через угол блока) — не меньше. Опора конца — первая ключевая точка от него.
     */
    double path;
    int pivotA, pivotB;
    boolean parked;
    boolean asleep;
    int still;
    double lastAx = Double.NaN, lastAy, lastAz, lastBx, lastBy, lastBz;

    Rope(int id, World world, boolean chain, RopeEnd a, RopeEnd b, double length, double segTarget, int maxSegs,
         int maxDisplays) {
        this.id = id;
        this.world = world;
        this.chain = chain;
        this.a = a;
        this.b = b;
        this.n = (int) Math.max(2, Math.min(maxSegs, Math.ceil(length / segTarget)));
        this.segLen = length / n;
        x = new double[n + 1]; y = new double[n + 1]; z = new double[n + 1];
        px = new double[n + 1]; py = new double[n + 1]; pz = new double[n + 1];
        this.stride = Math.max(1, (n + Math.max(1, maxDisplays) - 1) / Math.max(1, maxDisplays));
        this.m = (n + stride - 1) / stride;
        sentX = new double[m]; sentY = new double[m]; sentZ = new double[m];
        sentDx = new double[m]; sentDy = new double[m]; sentDz = new double[m];
        contact = new boolean[n + 1];
        java.util.Arrays.fill(sentX, Double.NaN);
        for (int i = 0; i <= n; i++) {
            double t = (double) i / n;
            x[i] = px[i] = a.x + (b.x - a.x) * t;
            y[i] = py[i] = a.y + (b.y - a.y) * t;
            z[i] = pz[i] = a.z + (b.z - a.z) * t;
        }
        // свободный конец повисает вниз от закреплённого
        if (!b.pinned()) for (int i = 0; i <= n; i++) { x[i] = px[i] = a.x; z[i] = pz[i] = a.z; y[i] = py[i] = a.y - segLen * i; }
    }

    double length() { return segLen * n; }

    /** Первый и последний узел картинки j. */
    int from(int j) { return j * stride; }
    int to(int j) { return Math.min(n, (j + 1) * stride); }

    boolean pinned(int i) { return i == 0 ? a.pinned() : i == n && b.pinned(); }

    RopeEnd end(int side) { return side == 0 ? a : b; }

    void setLength(double len) { segLen = len / n; }

    /** Один серверный тик симуляции. Возвращает макс. смещение узла (для сна). */
    double step(RopeSettings s, double gravity, RopeCollider col) {
        int sub = s.substeps;
        double h = PhysicsWorld.DT / sub;
        double gs = gravity * h * h;
        double damp = Math.pow(s.damping, 1.0 / sub);
        boolean pa = a.pinned(), pb = b.pinned();
        double maxMove = 0;
        java.util.Arrays.fill(contact, false);
        for (int st = 0; st < sub; st++) {
            if (pa) { x[0] = a.x; y[0] = a.y; z[0] = a.z; }
            if (pb) { x[n] = b.x; y[n] = b.y; z[n] = b.z; }
            for (int i = 0; i <= n; i++) {
                if (pinned(i)) continue;
                double vx = (x[i] - px[i]) * damp, vy = (y[i] - py[i]) * damp, vz = (z[i] - pz[i]) * damp;
                px[i] = x[i]; py[i] = y[i]; pz[i] = z[i];
                x[i] += vx; y[i] += vy - gs; z[i] += vz;
            }
            relax(s.iterations);
            if (s.collision && col != null) {
                for (int i = 0; i <= n; i++) {
                    if (!pinned(i) && col.push(this, i, s.radius, s.friction)) contact[i] = true;
                }
                relax(2);
            }
        }
        double sum = 0;
        for (int i = 0; i < n; i++) {
            double l = dist(i, i + 1);
            if (l > segLen) sum += l - segLen;
            double mx = x[i] - px[i], my = y[i] - py[i], mz = z[i] - pz[i];
            maxMove = Math.max(maxMove, mx * mx + my * my + mz * mz);
        }
        stretch = sum;
        keyPoints();
        return Math.sqrt(maxMove);
    }

    private void relax(int iters) {
        for (int k = 0; k < iters; k++) {
            // чередуем направление прохода — натяжение расходится симметрично
            boolean fwd = (k & 1) == 0;
            for (int s = 0; s < n; s++) {
                int i = fwd ? s : n - 1 - s;
                double dx = x[i + 1] - x[i], dy = y[i + 1] - y[i], dz = z[i + 1] - z[i];
                double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (d < 1e-9) continue;
                boolean p0 = pinned(i), p1 = pinned(i + 1);
                if (p0 && p1) continue;
                double diff = (d - segLen) / d;
                double w0 = p0 ? 0 : (p1 ? 1 : 0.5), w1 = p1 ? 0 : (p0 ? 1 : 0.5);
                x[i] += dx * w0 * diff; y[i] += dy * w0 * diff; z[i] += dz * w0 * diff;
                x[i + 1] -= dx * w1 * diff; y[i + 1] -= dy * w1 * diff; z[i + 1] -= dz * w1 * diff;
            }
        }
    }

    double dist(int i, int j) {
        double dx = x[j] - x[i], dy = y[j] - y[i], dz = z[j] - z[i];
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private void keyPoints() {
        int prev = 0;
        double p = 0;
        pivotA = -1;
        for (int i = 1; i < n; i++) {
            if (!contact[i]) continue;
            p += dist(prev, i);
            if (pivotA < 0) pivotA = i;
            prev = i;
        }
        p += dist(prev, n);
        if (pivotA < 0) pivotA = n;
        pivotB = prev;
        path = p;
    }

    /** Есть узлы в контакте между концами (верёвка огибает блоки). */
    boolean wrapped() { return pivotA != n; }

    /**
     * Ошибка натяжения (путь − длина) при конце side в точке e; второй конец — как на прошлом шаге.
     * &gt; 0 — натянута.
     */
    double tension(int side, double ex, double ey, double ez) {
        int idx = side == 0 ? 0 : n;
        int pv = side == 0 ? pivotA : pivotB;
        double dx = x[pv] - ex, dy = y[pv] - ey, dz = z[pv] - ez;
        return path - dist(idx, pv) + Math.sqrt(dx * dx + dy * dy + dz * dz) - length();
    }

    /** Ближайшее расстояние от луча (o, d — единичный) до верёвки в пределах reach; NaN — нет. */
    double rayDistance(double ox, double oy, double oz, double dx, double dy, double dz, double reach) {
        double best = Double.NaN;
        for (int i = 0; i <= n; i++) {
            double wx = x[i] - ox, wy = y[i] - oy, wz = z[i] - oz;
            double t = wx * dx + wy * dy + wz * dz;
            if (t < 0 || t > reach) continue;
            double qx = wx - dx * t, qy = wy - dy * t, qz = wz - dz * t;
            double d = Math.sqrt(qx * qx + qy * qy + qz * qz);
            if (Double.isNaN(best) || d < best) best = d;
        }
        return best;
    }
}
