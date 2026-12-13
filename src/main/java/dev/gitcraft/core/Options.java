package dev.gitcraft.core;

import java.io.IOException;
import java.nio.file.*;
import java.util.Properties;

public final class Options {
    public static volatile int minutes = 10, lease = 30, cacheMiB = 768;
    public static volatile boolean hud = true, checkMods = true, notifications = true, merge = true, retry = true;
    private static Path file;
    private Options() {}
    public static int renewal() { return Math.min(5, lease / 3); }
    public static long budget() { return (long)cacheMiB << 20; }
    public static void load(Path path) throws IOException {
        file = path;
        if (Files.exists(path)) apply(Disk.read(path));
        else save();
    }
    public static void apply(Properties p) throws IOException {
        minutes = number(p, "save-minutes", 10, 1, 1440);
        lease = number(p, "lease-minutes", 30, 15, 120);
        cacheMiB = number(p, "cache-mib", 768, 0, 16384);
        hud = flag(p,"hud");
        checkMods = flag(p,"check-mods");
        notifications = flag(p,"notifications");
        merge = flag(p,"merge-profiles");
        retry = flag(p,"retry");
    }
    private static boolean flag(Properties p, String key) throws IOException {
        String v = p.getProperty(key,"true").strip();
        if (!v.equalsIgnoreCase("true") && !v.equalsIgnoreCase("false")) throw new IOException(key+" = true / false");
        return Boolean.parseBoolean(v);
    }
    private static int number(Properties p, String key, int fallback, int min, int max) throws IOException {
        try {
            int n = Integer.parseInt(p.getProperty(key,""+fallback).strip());
            if (n>=min && n<=max) return n;
        } catch (NumberFormatException ignored) {}
        throw new IOException(key+" = "+min+"…"+max);
    }
    public static void save() throws IOException {
        Properties p = new Properties();
        p.setProperty("save-minutes",""+minutes);
        p.setProperty("lease-minutes",""+lease);
        p.setProperty("cache-mib",""+cacheMiB);
        p.setProperty("hud",""+hud);
        p.setProperty("check-mods",""+checkMods);
        p.setProperty("notifications",""+notifications);
        p.setProperty("merge-profiles",""+merge);
        p.setProperty("retry",""+retry);
        Disk.write(file,p);
    }
}
