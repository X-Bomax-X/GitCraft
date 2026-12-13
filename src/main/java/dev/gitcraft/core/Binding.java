package dev.gitcraft.core;

import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;

/** All operations for one binding are serialized by an OS lock held for the whole game session. */
public final class Binding implements AutoCloseable {
    private final Path home, world, journal, config;
    private final FileChannel channel;
    private final FileLock lock;
    private WorldGit git;
    private DownloadProgress upload = DownloadProgress.NONE;
    public void uploadProgress(DownloadProgress listener) { upload=listener; if (git!=null) git.upload=listener; }
    public long cacheSize() throws IOException {
        return CacheStorage.size(home.resolve("cache")) + CacheStorage.size(home.resolve("cache-objects"));
    }
    public void cleanup() {
        git=null;
        CacheStorage.trim(home,0);
    }
    public void detach() throws IOException {
        if (pending()) throw new IOException("Pending sync");
        if (Files.exists(world)) try (var guard=lockSave()) { /* refuse an open save */ }
        Files.deleteIfExists(home.resolve("joined"));
        Files.deleteIfExists(config);
        cleanup();
    }
    public Path rollback(String expected, String revision, String name, DownloadProgress progress) throws IOException {
        if (pending()) throw new IOException("Pending sync");
        var current = git().read(progress);
        if (!current.sha().equals(expected) || current.busy() && !current.expired()) throw new IOException("Мир занят или изменился. Обновите историю.");
        if (Files.exists(world)) try (var guard=lockSave()) { /* offline only */ }
        WorldGit.space(home,Math.multiplyExact(current.value("size"),2));
        Path incoming = Files.createTempDirectory(home, "history-");
        Path backup = home.resolve("before-rollback-"+UUID.randomUUID());
        try {
            git().restore(incoming,progress);
            Files.move(incoming,backup,StandardCopyOption.ATOMIC_MOVE);
            Files.createDirectory(incoming);
            git().fetch(revision,progress);
            git().restore(incoming,progress);
            check.validate(incoming);
            git().actor = name+" ↩ "+revision.substring(0,7);
            git().update(current,"","",current.finished(),incoming);
            return backup;
        } finally { Disk.delete(incoming); }
    }
    public void openClient(String nick, DownloadProgress progress) throws IOException {
        open(nick, progress, false, true);
    }
    public void clientReady() throws IOException {
        var p = Disk.read(journal);
        if (!"starting".equals(p.getProperty("phase"))) throw new IOException("Invalid startup phase");
        String token = sessionToken(p);
        git().renew(token);
        savePhase("ready",token);
    }

    @FunctionalInterface
    public interface WorldCheck { void validate(Path directory) throws IOException; }
    private final WorldCheck check;

    public Binding(Path home, Path world) throws IOException {
        this(home, world, directory -> {});
    }

    public Binding(Path home, Path world, WorldCheck check) throws IOException {
        this.check = check;
        this.home = Files.createDirectories(home);
        this.world = world;
        this.journal = home.resolve("pending.properties");
        this.config = home.resolve("binding.properties");
        channel = FileChannel.open(home.resolve("device.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock acquired = null;
        try {
            acquired = channel.tryLock();
        } catch (OverlappingFileLockException ignored) {
        } finally {
            if (acquired == null) channel.close();
        }
        if (acquired == null) throw new IOException("Этот мир уже открыт другим процессом на устройстве");
        lock = acquired;
        CacheStorage.trim(home);
    }

    public void configure(String origin) throws IOException {
        if (Files.exists(config)) {
            if (!Disk.read(config).getProperty("origin").equals(origin))
                throw new IOException("Эта папка уже связана с другим репозиторием");
            return;
        }
        var p = new Properties();
        p.setProperty("origin", origin);
        p.setProperty("folder", world.getFileName().toString());
        Disk.write(config, p);
    }

    private WorldGit git() throws IOException {
        if (git == null) git = new WorldGit(home.resolve("cache"), Disk.read(config).getProperty("origin"));
        git.upload=upload;
        return git;
    }

    public WorldGit.Head inspect() throws IOException { return git().read(); }

    public void forceRelease(WorldGit.Head expected) throws IOException {
        var current = inspect();
        if (!expected.busy() || !current.sha().equals(expected.sha()))
            throw new IOException("Состояние мира изменилось. Проверьте владельца ещё раз");
        git().update(current, "", "", current.finished(), null);
    }

    private void savePhase(String phase, String token) throws IOException {
        var p = new Properties();
        p.setProperty("phase", phase);
        p.setProperty("token", token);
        Disk.write(journal, p);
    }

    public boolean pending() { return Files.exists(journal); }

    public void open(String nick) throws IOException { open(nick, DownloadProgress.NONE); }

    public void open(String nick, DownloadProgress progress) throws IOException {
        open(nick, progress, false, false);
    }

    /** Returns false when vanilla must generate the first world before it can be published. */
    public boolean openServer(String origin, String name) throws IOException {
        return openServer(origin,name,DownloadProgress.NONE);
    }
    public boolean openServer(String origin, String name, DownloadProgress progress) throws IOException {
        boolean initial = Files.notExists(config);
        configure(origin);
        try {
            return open(name, progress, true, true);
        } catch (IOException | RuntimeException e) {
            // A typo in the first server config must be correctable on the next launch.
            if (initial && !pending() && Files.notExists(home.resolve("joined"))) Files.deleteIfExists(config);
            throw e;
        }
    }

    private boolean open(String nick, DownloadProgress progress, boolean generate, boolean starting) throws IOException {
        if (pending()) recover();
        progress.show("Подключаемся к репозиторию", -1);
        var hint=git().preview();
        if (hint!=null) {
            if (hint.busy() && !hint.expired()) throw occupied(hint);
            WorldGit.space(home,Math.multiplyExact(hint.value("size"),3));
        }
        var current = git().read(progress);
        if (current.busy() && !current.expired()) throw occupied(current);
        boolean first = current.sha().isEmpty();
        boolean joined = Files.exists(home.resolve("joined"));
        if (first && joined) throw new IOException("Ветка связанного мира исчезла. Проверьте репозиторий");
        boolean empty = Files.notExists(world);
        if (generate && !joined && Files.isDirectory(world, LinkOption.NOFOLLOW_LINKS)) {
            try (var files = Files.list(world)) { empty = files.findAny().isEmpty(); }
        }
        if (generate && first && empty) return false;
        if (!first && !joined && !empty)
            throw new IOException("В репозитории уже есть мир. Для загрузки укажите свободное имя папки");
        if (first && !Files.isRegularFile(world.resolve("level.dat")))
            throw new IOException("Для первой отправки укажите папку существующего мира с level.dat");
        String token = UUID.randomUUID().toString();
        savePhase("claim", token);
        try {
            if (first) {
                try (var guard = lockSave()) {
                    check.validate(world);
                    git().update(current, token, nick, current.finished(), world);
                }
            } else {
                var claim = git().update(current, token, nick, current.finished(), null);
                install(progress);
                if (claim.expires() - System.currentTimeMillis() < java.util.concurrent.TimeUnit.MINUTES.toMillis(25)) renew();
            }
            Files.writeString(home.resolve("joined"), "1");
            savePhase(starting ? "starting" : "ready", token);
            return true;
        } catch (IOException e) {
            // A rejected race can now display the winner. Keep the journal on uncertain delivery.
            try {
                var latest = inspect();
                if (latest.owner().equals(token)) {
                    // Failure during download or validation: release only our exact claim.
                    git().update(latest, "", "", latest.finished(), null);
                    Files.deleteIfExists(journal);
                } else {
                    Files.deleteIfExists(journal);
                    if (latest.busy()) throw occupied(latest);
                }
            } catch (Occupied occupied) { throw occupied; }
            catch (IOException cleanup) { e.addSuppressed(cleanup); }
            throw e;
        }
    }

    /** The dedicated server already holds session.lock. Claim only an empty remote branch. */
    public void publishGenerated(String name) throws IOException {
        var head = inspect();
        if (!head.sha().isEmpty()) throw new IOException("В репозитории уже появился мир. Локальная генерация сохранена отдельно");
        String token = UUID.randomUUID().toString();
        savePhase("claim", token);
        check.validate(world);
        git().update(head, token, name, "", world);
        Files.writeString(home.resolve("joined"), "1");
        savePhase("ready", token);
    }

    /** Recheck ownership after potentially long datapack loading, before admitting players. */
    public void serverStarted() throws IOException {
        String token = sessionToken(Disk.read(journal));
        git().renew(token);
        savePhase("ready", token);
    }

    private static String sessionToken(Properties pending) throws IOException {
        String token = pending.getProperty("token");
        if (token == null || token.isBlank()) throw new IOException("Повреждён журнал сеанса GitCraft");
        return token;
    }

    private static final class Occupied extends IOException {
        Occupied(String nick) { super("Мир занят. Владелец сеанса: " + nick); }
    }

    public static final class ArchivedConflict extends IOException {
        ArchivedConflict(Path copy) { super("Владелец мира изменился. Локальная копия сохранена: " + copy); }
    }

    private static IOException occupied(WorldGit.Head head) { return new Occupied(head.nick()); }

    private FileChannel lockSave() throws IOException {
        if (!Files.isDirectory(world, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(world.resolve("session.lock")))
            throw new IOException("Папка локального мира недоступна");
        var c = FileChannel.open(world.resolve("session.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            if (c.tryLock() == null) throw new IOException("Папка мира занята Minecraft");
            return c;
        } catch (OverlappingFileLockException e) {
            c.close();
            throw new IOException("Папка мира занята Minecraft", e);
        } catch (IOException e) { c.close(); throw e; }
    }

    private void install(DownloadProgress progress) throws IOException {
        Files.createDirectories(world.getParent());
        Path incoming = Files.createTempDirectory(home, "download-");
        try {
            var tip=git().latest();
            if (tip!=null) WorldGit.space(home,tip.value("size"));
            git().restore(incoming, progress);
            check.validate(incoming);
            Path previous = home.resolve("previous-world");
            boolean moved = false;
            if (Files.exists(world)) {
                try (var guard = lockSave()) { /* Check vanilla's world lock before swapping directories. */ }
                Path retired=home.resolve("previous-retired-"+UUID.randomUUID());
                if (Files.exists(previous)) Files.move(previous,retired,StandardCopyOption.ATOMIC_MOVE);
                try {
                    for (int attempt=0;;attempt++) {
                        try { Files.move(world,previous,StandardCopyOption.ATOMIC_MOVE); break; }
                        catch (AccessDeniedException locked) {
                            if (attempt==3) throw new IOException("Close other programs using the world / Закройте программы, занявшие папку "+world,locked);
                            try { Thread.sleep(150L<<attempt); }
                            catch (InterruptedException stopped) { Thread.currentThread().interrupt(); throw new IOException(stopped); }
                        }
                    }
                } catch (IOException failure) {
                    if (Files.exists(retired) && Files.notExists(previous)) Files.move(retired,previous,StandardCopyOption.ATOMIC_MOVE);
                    throw failure;
                }
                try { Disk.delete(retired); } catch (IOException keep) {
                    org.slf4j.LoggerFactory.getLogger("GitCraft").warn("Previous backup retained: {}",retired);
                }
                moved = true;
            }
            try {
                Files.move(incoming, world, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException error) {
                if (moved && Files.notExists(world)) {
                    try { Files.move(previous, world, StandardCopyOption.ATOMIC_MOVE); }
                    catch (IOException rollback) { error.addSuppressed(rollback); }
                }
                throw error;
            }
        } finally { Disk.delete(incoming); }
    }

    public void renew() throws IOException {
        git().renew(sessionToken(Disk.read(journal)));
    }

    public void checkpoint(Path frozenCopy) throws IOException {
        if (CacheStorage.rotateIfLarge(home)) git = null;
        var current = git().latest();
        if (current==null) current=inspect();
        String token = sessionToken(Disk.read(journal));
        if (!current.owner().equals(token)) throw new WorldGit.LeaseLost();
        check.validate(frozenCopy);
        try { git().update(current, token, current.nick(), current.finished(), frozenCopy); }
        catch (IOException failure) {
            if (!token.equals(inspect().owner())) throw new WorldGit.LeaseLost();
            throw failure;
        }
    }

    /** Called with no running integrated server, also after a crash or a lost push reply. */
    public void finishWithRetry() throws IOException {
        for (int attempt=0;;attempt++) {
            try { recover(); return; }
            catch (IOException error) {
                if (!Options.retry || !pending() || attempt>=2
                        || !(error instanceof org.eclipse.jgit.errors.TransportException
                             || error.getCause() instanceof org.eclipse.jgit.api.errors.TransportException)) throw error;
                try { Thread.sleep(1000L<<attempt); }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); throw error; }
            }
        }
    }

    public void recover() throws IOException {
        if (!pending()) return;
        var p = Disk.read(journal);
        String token = sessionToken(p);
        String phase = p.getProperty("phase", "");
        if (!Set.of("claim", "starting", "ready").contains(phase))
            throw new IOException("Неизвестный этап сохранения. Проверьте " + journal);
        var current = inspect();
        if (token.equals(current.owner())) {
            if ("ready".equals(phase)) {
                try (var guard = lockSave()) {
                    check.validate(world);
                    git().update(current, "", "", token, world);
                }
            } else {
                git().update(current, "", "", current.finished(), null);
                // The initial upload may have succeeded before the acknowledgement was received.
                if (Files.isRegularFile(world.resolve("level.dat"))) Files.writeString(home.resolve("joined"), "1");
            }
        } else if ("ready".equals(phase) && !token.equals(current.finished())) {
            // Manual takeover or a long-lost acknowledgement. Preserve an independent local copy.
            Path preserved = home.resolve("recovered-" + UUID.randomUUID());
            try (var guard = lockSave()) { Disk.copyWorld(world, preserved); }
            Files.delete(journal);
            throw new ArchivedConflict(preserved);
        }
        Files.deleteIfExists(journal);
    }

    @Override public void close() throws IOException {
        if (lock.isValid()) CacheStorage.trim(home);
        try { lock.release(); } finally { channel.close(); }
    }
}

