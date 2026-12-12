package dev.tearsmilk.alfheim.ragdoll;

import com.destroystokyo.paper.profile.PlayerProfile;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.profile.PlayerTextures;

/**
 * Цвета тела куклы по скину игрока: скачиваем PNG скина (асинхронно), усредняем передние грани
 * торса/руки/ноги (с учётом второго слоя) и подбираем ближайший по цвету блок из палитры.
 */
final class SkinColors {
    private final JavaPlugin plugin;
    private final Map<String, Material[]> cache = new ConcurrentHashMap<>();
    private final Set<String> pending = ConcurrentHashMap.newKeySet();
    private final Set<String> failed = ConcurrentHashMap.newKeySet();
    private volatile boolean stopped;

    SkinColors(JavaPlugin plugin) { this.plugin = plugin; }

    /** Ключ скина профиля (URL текстуры) или null, если текстур нет. */
    static String key(PlayerProfile p) {
        try {
            URL u = p == null ? null : p.getTextures().getSkin();
            return u == null ? null : u.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    static boolean slim(PlayerProfile p) {
        try {
            return p.getTextures().getSkinModel() == PlayerTextures.SkinModel.SLIM;
        } catch (Throwable t) {
            return false;
        }
    }

    Material[] cached(String key) { return key == null ? null : cache.get(key); }

    /** Скачать и посчитать цвета, если ещё не; onReady вызывается в главном потоке. */
    void fetch(PlayerProfile p, Consumer<String> onReady) {
        String key = key(p);
        if (key == null || stopped) return;
        if (cache.containsKey(key)) {
            if (onReady != null) onReady.accept(key);
            return;
        }
        if (failed.contains(key) || failed.size() > 4096 && clearFailed()) return;
        if (!pending.add(key)) return;
        boolean slim = slim(p);
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                BufferedImage img = download(key);
                if (img != null && !stopped) {
                    cache.put(key, sample(img, slim));
                    if (onReady != null && plugin.isEnabled()) {
                        Bukkit.getScheduler().runTask(plugin, () -> onReady.accept(key));
                    }
                }
            } catch (Throwable t) {
                failed.add(key); // не долбить сервер повторно тем же адресом
                plugin.getLogger().fine("[ragdoll] скин не скачан: " + t);
            } finally {
                pending.remove(key);
            }
        });
    }

    void shutdown() { stopped = true; }

    private boolean clearFailed() { failed.clear(); return false; }

    /** Скины только с серверов Mojang; PNG скина — 64×64 или 64×32, файл не больше 64 КБ. */
    private static final String HOST = "textures.minecraft.net";
    private static final int MAX_BYTES = 64 * 1024;

    private static BufferedImage download(String url) throws Exception {
        URI uri = URI.create(url);
        String host = uri.getHost();
        String scheme = uri.getScheme();
        if (host == null || !host.equalsIgnoreCase(HOST) || uri.getPort() != -1 && uri.getPort() != 443 && uri.getPort() != 80
                || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) || uri.getUserInfo() != null) {
            throw new IllegalArgumentException("не текстура Mojang: " + host);
        }
        URI safe = new URI("https", null, HOST, -1, uri.getPath() == null || uri.getPath().isEmpty() ? "/" : uri.getPath(), null, null);
        HttpURLConnection c = (HttpURLConnection) safe.toURL().openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(5000);
        c.setReadTimeout(10000);
        c.setRequestProperty("User-Agent", "Alfheim");
        try {
            if (c.getResponseCode() != 200) throw new java.io.IOException("HTTP " + c.getResponseCode());
            long len = c.getContentLengthLong();
            if (len > MAX_BYTES) throw new java.io.IOException("скин слишком большой: " + len);
            byte[] data;
            try (InputStream in = c.getInputStream()) {
                data = in.readNBytes(MAX_BYTES + 1);
            }
            if (data.length > MAX_BYTES) throw new java.io.IOException("скин слишком большой");
            return decode(data);
        } finally {
            c.disconnect();
        }
    }

    /** Размеры проверяются по заголовку до декодирования пикселей (защита от «PNG-бомбы»). */
    private static BufferedImage decode(byte[] data) throws java.io.IOException {
        try (javax.imageio.stream.ImageInputStream in = ImageIO.createImageInputStream(new java.io.ByteArrayInputStream(data))) {
            if (in == null) throw new java.io.IOException("нет потока изображения");
            java.util.Iterator<javax.imageio.ImageReader> it = ImageIO.getImageReaders(in);
            if (!it.hasNext()) throw new java.io.IOException("не изображение");
            javax.imageio.ImageReader r = it.next();
            try {
                r.setInput(in, true, true);
                int w = r.getWidth(0), h = r.getHeight(0);
                if (w != 64 || h != 64 && h != 32) throw new java.io.IOException("размер скина " + w + "x" + h);
                return r.read(0);
            } finally {
                r.dispose();
            }
        }
    }

    // ------------------------------------------------------------------ сэмплинг

    static Material[] sample(BufferedImage img, boolean slim) {
        boolean modern = img.getHeight() >= 64;
        int armW = slim ? 3 : 4;
        Material[] out = DollLook.STEVE.clone();
        put(out, DollLook.SHIRT, avg(img, modern, 20, 20, 8, 8));
        put(out, DollLook.WAIST, avg(img, modern, 20, 28, 8, 4));
        put(out, DollLook.SLEEVE, avg(img, modern, 44, 20, armW, 8));
        put(out, DollLook.HAND, avg(img, modern, 44, 28, armW, 4));
        put(out, DollLook.PANTS, avg(img, modern, 4, 20, 4, 9));
        put(out, DollLook.SHOES, avg(img, modern, 4, 29, 4, 3));
        return out;
    }

    private static void put(Material[] out, int slot, int[] rgb) {
        if (rgb != null) out[slot] = nearest(rgb[0], rgb[1], rgb[2]);
    }

    /** Средний цвет прямоугольника; второй слой (y+16 у скинов 64×64) перекрывает базовый. */
    private static int[] avg(BufferedImage img, boolean overlay, int x0, int y0, int w, int h) {
        long r = 0, g = 0, b = 0, n = 0;
        for (int x = x0; x < x0 + w; x++) {
            for (int y = y0; y < y0 + h; y++) {
                if (x >= img.getWidth() || y >= img.getHeight()) continue;
                int argb = img.getRGB(x, y);
                if (overlay && y + 16 < img.getHeight()) {
                    int o = img.getRGB(x, y + 16);
                    if ((o >>> 24) >= 128) argb = o;
                }
                if ((argb >>> 24) < 128) continue;
                r += argb >> 16 & 0xFF;
                g += argb >> 8 & 0xFF;
                b += argb & 0xFF;
                n++;
            }
        }
        return n == 0 ? null : new int[]{(int) (r / n), (int) (g / n), (int) (b / n)};
    }

    /** Средние цвета текстур блоков (RGB). */
    private static final Object[][] PALETTE = {
            {Material.WHITE_CONCRETE, 207, 213, 214}, {Material.ORANGE_CONCRETE, 224, 97, 0},
            {Material.MAGENTA_CONCRETE, 169, 48, 159}, {Material.LIGHT_BLUE_CONCRETE, 36, 137, 199},
            {Material.YELLOW_CONCRETE, 241, 175, 21}, {Material.LIME_CONCRETE, 94, 168, 24},
            {Material.PINK_CONCRETE, 214, 101, 143}, {Material.GRAY_CONCRETE, 55, 58, 62},
            {Material.LIGHT_GRAY_CONCRETE, 125, 125, 115}, {Material.CYAN_CONCRETE, 21, 119, 136},
            {Material.PURPLE_CONCRETE, 100, 32, 156}, {Material.BLUE_CONCRETE, 45, 47, 143},
            {Material.BROWN_CONCRETE, 96, 60, 32}, {Material.GREEN_CONCRETE, 73, 91, 36},
            {Material.RED_CONCRETE, 142, 33, 33}, {Material.BLACK_CONCRETE, 8, 10, 15},
            {Material.WHITE_TERRACOTTA, 210, 178, 161}, {Material.ORANGE_TERRACOTTA, 162, 84, 38},
            {Material.MAGENTA_TERRACOTTA, 150, 88, 109}, {Material.LIGHT_BLUE_TERRACOTTA, 113, 109, 138},
            {Material.YELLOW_TERRACOTTA, 186, 133, 35}, {Material.LIME_TERRACOTTA, 104, 118, 53},
            {Material.PINK_TERRACOTTA, 162, 78, 79}, {Material.GRAY_TERRACOTTA, 58, 42, 36},
            {Material.LIGHT_GRAY_TERRACOTTA, 135, 107, 98}, {Material.CYAN_TERRACOTTA, 87, 91, 91},
            {Material.PURPLE_TERRACOTTA, 118, 70, 86}, {Material.BLUE_TERRACOTTA, 74, 60, 91},
            {Material.BROWN_TERRACOTTA, 77, 51, 36}, {Material.GREEN_TERRACOTTA, 76, 83, 42},
            {Material.RED_TERRACOTTA, 143, 61, 47}, {Material.BLACK_TERRACOTTA, 37, 23, 16},
            {Material.TERRACOTTA, 152, 94, 68}, {Material.WHITE_WOOL, 234, 236, 237},
            {Material.LIGHT_BLUE_WOOL, 58, 175, 217}, {Material.YELLOW_WOOL, 249, 198, 40},
            {Material.LIME_WOOL, 112, 185, 26}, {Material.PINK_WOOL, 238, 141, 172},
            {Material.RED_WOOL, 161, 39, 35}, {Material.BIRCH_PLANKS, 192, 175, 121},
            {Material.PACKED_MUD, 142, 107, 80}, {Material.SMOOTH_SANDSTONE, 223, 214, 170},
            {Material.SNOW_BLOCK, 249, 254, 254}, {Material.COAL_BLOCK, 16, 15, 15},
            {Material.PRISMARINE, 99, 156, 151}, {Material.GOLD_BLOCK, 246, 208, 62},
    };

    /** Ближайший блок по «redmean» (взвешенное расстояние, близкое к восприятию). */
    static Material nearest(int r, int g, int b) {
        Material best = Material.GRAY_CONCRETE;
        double bd = Double.MAX_VALUE;
        for (Object[] e : PALETTE) {
            int pr = (Integer) e[1], pg = (Integer) e[2], pb = (Integer) e[3];
            double rm = (r + pr) / 2.0;
            double dr = r - pr, dg = g - pg, db = b - pb;
            double d = (2 + rm / 256) * dr * dr + 4 * dg * dg + (2 + (255 - rm) / 256) * db * db;
            if (d < bd) { bd = d; best = (Material) e[0]; }
        }
        return best;
    }
}
