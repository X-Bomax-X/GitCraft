package dev.gitcraft.core;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.util.Comparator;
import java.util.UUID;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Rebuildable data only. Never prune world copies, bindings or recovery journals. */
public final class CacheStorage {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("GitCraft");

    private CacheStorage() {}

    public static long size(Path dir) throws IOException {
        if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) return 0;
        try (var files = Files.walk(dir)) {
            long total = 0;
            for (var it = files.iterator(); it.hasNext();) {
                Path p = it.next();
                if (Files.isRegularFile(p, NOFOLLOW_LINKS)) total += Files.size(p);
            }
            return total;
        }
    }

    private static void drop(Path dir) throws IOException {
        for (int attempt = 0; attempt < 4; attempt++) {
            if (!Files.isDirectory(dir, NOFOLLOW_LINKS) || !Files.notExists(dir.resolve("level.dat"), NOFOLLOW_LINKS)) return;
            try {
                Disk.delete(dir);
                return;
            } catch (DirectoryNotEmptyException | AccessDeniedException busy) {
                if (attempt == 3) throw busy;
                try { Thread.sleep(50L << attempt); }
                catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    throw busy;
                }
            }
        }
    }

    // Called only under device.lock. Git push acknowledgements and recovery use the
    // working world, pending.properties and the remote state, never these two directories.
    static long trim(Path home, long available) {
        try {
            drop(home.resolve("cache"));
            try (var files = Files.list(home)) {
                for (Path path : files.toList()) {
                    String name = path.getFileName().toString();
                    if ((name.matches("(download|history)-[0-9]+") || name.matches("checkpoint-[0-9]+")
                            && Files.notExists(home.resolve("pending.properties"))) && Files.isDirectory(path, NOFOLLOW_LINKS))
                        Disk.delete(path);
                    if (name.matches("(chunk|fetch-|repair-|write-)[0-9]+[.]tmp") && Files.isRegularFile(path, NOFOLLOW_LINKS))
                        Files.deleteIfExists(path);
                }
            }
            Path db = home.resolve("cache-objects");
            long bytes = size(db);
            if (bytes <= available) return available - bytes;
            drop(db);
        } catch (IOException | RuntimeException e) {
            LOG.warn("Не удалось очистить кэш {}", home, e);
        }
        return available;
    }

    static void trim(Path home) { trim(home, Options.budget()); }

    static boolean rotateIfLarge(Path home) throws IOException {
        Path db = home.resolve("cache-objects");
        long bytes = size(db);
        // Avoid downloading a large world again every time it saves.
        if (bytes > Options.budget() && bytes > size(home.resolve("cache")) + (256L << 20)) {
            drop(db);
            return true;
        }
        return false;
    }

    private static long inactive(Path dir, long budget) {
        if (!Files.isDirectory(dir, NOFOLLOW_LINKS) ||
                !Files.isRegularFile(dir.resolve("device.lock"), NOFOLLOW_LINKS)) return budget;
        try (var channel = FileChannel.open(dir.resolve("device.lock"), StandardOpenOption.WRITE, NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            if (lock != null) return trim(dir, budget);
        } catch (OverlappingFileLockException active) {
            // A live binding owns its cache.
        } catch (IOException e) {
            LOG.warn("Не удалось проверить кэш {}", dir, e);
        }
        return budget;
    }

    public static void maintainClient(Path worlds) {
        Path root = worlds.getParent();
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return;
        try (var entries = Files.list(root)) {
            for (Path dir : entries.toList())
                if (dir.getFileName().toString().matches("status-[0-9]+")
                        && Files.isRegularFile(dir.resolve("binding.properties"), NOFOLLOW_LINKS))
                    inactive(dir, 0);
        } catch (IOException e) { LOG.warn("Не удалось проверить старый кэш GitCraft", e); }
        if (!Files.isDirectory(worlds, NOFOLLOW_LINKS)) return;
        try (var entries = Files.list(worlds)) {
            long remaining = Options.budget();
            for (Path dir : entries.sorted(Comparator.comparingLong((Path p) -> p.toFile().lastModified()).reversed()).toList()) {
                try { UUID.fromString(dir.getFileName().toString()); }
                catch (IllegalArgumentException ignored) { continue; }
                remaining = inactive(dir, remaining);
            }
        } catch (IOException e) { LOG.warn("Не удалось проверить кэш миров", e); }
    }
}
