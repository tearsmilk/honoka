package dev.tearsmilk.alfheim.physics;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import org.bukkit.plugin.java.JavaPlugin;

/** Достаёт нативку jolt-jni из jar в plugins/Alfheim/natives и грузит её. */
public final class JoltNatives {
    private static final String LINUX = "linux/x86-64/com/github/stephengold/libjoltjni.so";
    private static final String WINDOWS = "windows/x86-64/com/github/stephengold/joltjni.dll";
    private static Boolean loaded;
    private static String error = "";

    private JoltNatives() {}

    public static synchronized boolean load(JavaPlugin plugin, String version) {
        if (loaded != null) return loaded;
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (!(arch.contains("amd64") || arch.contains("x86_64"))) {
            return fail("архитектура " + arch + " не поддержана (в jar только x86-64)");
        }
        String res = os.contains("win") ? WINDOWS : LINUX;
        try (InputStream in = JoltNatives.class.getClassLoader().getResourceAsStream(res)) {
            if (in == null) return fail("в jar нет нативки " + res + " (ОС: " + os + ")");
            File dir = new File(plugin.getDataFolder(), "natives");
            if (!dir.isDirectory() && !dir.mkdirs()) return fail("не создать папку " + dir);
            String name = res.substring(res.lastIndexOf('/') + 1);
            int dot = name.lastIndexOf('.');
            File out = new File(dir, name.substring(0, dot) + "-" + version + name.substring(dot));
            File tmp = new File(dir, out.getName() + ".tmp");
            Files.copy(in, tmp.toPath(), StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(tmp.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception e) {
                Files.move(tmp.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            System.load(out.getAbsolutePath());
            loaded = true;
            return true;
        } catch (UnsatisfiedLinkError e) {
            String m = String.valueOf(e.getMessage());
            return fail(m.contains("another classloader")
                    ? "нативка уже загружена другим загрузчиком (плагин перезагружен без рестарта) — перезапусти сервер"
                    : "UnsatisfiedLinkError: " + m);
        } catch (Throwable t) {
            return fail(t.toString());
        }
    }

    private static boolean fail(String why) {
        error = why;
        loaded = false;
        return false;
    }

    public static String error() { return error; }
}
