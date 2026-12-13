package dev.gitcraft.core;

import java.nio.file.*;
import java.util.concurrent.*;
import java.io.IOException;

public final class SyncScenario {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static String attempt(Binding binding) throws Exception {
        try { binding.open("Alex"); return "ok"; }
        catch (IOException e) { return e.getMessage(); }
    }

    private static void compareWorlds(Path source, Path restored) throws IOException {
        try (var originals = Files.walk(source); var copies = Files.walk(restored)) {
            var expected = originals.map(source::relativize).filter(p -> !p.equals(Path.of("session.lock"))).sorted().toList();
            var actual = copies.map(restored::relativize).sorted().toList();
            check(actual.equals(expected), "world directory contents differ");
            for (Path path : expected) {
                if (Files.isDirectory(source.resolve(path))) check(Files.isDirectory(restored.resolve(path)), "directory: " + path);
                else check(Files.mismatch(source.resolve(path), restored.resolve(path)) == -1, "file contents: " + path);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("gitcraft-scenario");
        Path remote = tmp.resolve("remote.git");
        try {
            AccountScenario.run(tmp.resolve("accounts"));
            try (var init = org.eclipse.jgit.api.Git.init().setBare(true).setDirectory(remote.toFile()).call()) { }
            if (args.length == 1) {
                var legacy = new WorldGit(tmp.resolve("legacy-cache"), Path.of(args[0]).toAbsolutePath().toString());
                check(!legacy.read().busy(), "legacy fixture should be free");
                Path restored = Files.createDirectory(tmp.resolve("legacy-world"));
                legacy.restore(restored);
                check(Files.readString(restored.resolve("gitcraft-smoke.txt")).equals("after-exit"), "legacy world data");
                System.out.println("PASS: native Git 0.1 world restored with JGit");
            }
            Path a = Files.createDirectories(tmp.resolve("a/saves/Mир"));
            Path b = tmp.resolve("b/saves/Мир");
            Files.writeString(a.resolve("level.dat"), "initial");
            for (String file : java.util.List.of("datapacks/quests/pack.mcmeta", "datapacks/quests/data/demo/functions/start.mcfunction",
                    "datapacks/второй пак.zip", "dimensions/demo/moon/region/r.-1.0.mca",
                    "data/demo_machines.dat", "serverconfig/machines.toml", "custom mod/.private", "custom mod/no-extension")) {
                Path path = a.resolve(file);
                Files.createDirectories(path.getParent());
                Files.write(path, new byte[]{0, 10, 13, -1, 7});
            }
            Files.createDirectories(a.resolve("custom mod/empty"));
            byte[] chunks = new byte[9 * 1024 * 1024];
            new java.util.Random(27).nextBytes(chunks);
            Files.write(Files.createDirectories(a.resolve("region")).resolve("r.0.0.mca"), chunks);
            try (var left = new Binding(tmp.resolve("a/gitcraft"), a);
                 var right = new Binding(tmp.resolve("b/gitcraft"), b)) {
                left.configure(remote.toString());
                right.configure(remote.toString());
                left.open("Alex");
                left.renew();
                check(attempt(right).contains("Alex"), "same nick must be blocked");
                Files.writeString(a.resolve("level.dat"), "checkpoint");
                Path frozen = tmp.resolve("frozen");
                Disk.copyWorld(a, frozen);
                left.checkpoint(frozen);
                check(right.inspect().busy(), "checkpoint must retain lock");
                Path preview = Files.createDirectory(tmp.resolve("preview"));
                var observer = new WorldGit(tmp.resolve("observer"), remote.toString());
                var stages = new java.util.ArrayList<String>();
                DownloadProgress progress = (label, percent) -> {
                    check(percent >= -1 && percent <= 100, "invalid percentage");
                    stages.add(label + "/" + percent);
                };
                observer.read(progress);
                check(Files.isRegularFile(tmp.resolve("observer-objects/shallow")), "full history fetched");
                observer.restore(preview, progress);
                check(stages.stream().anyMatch(stage -> stage.startsWith("Скачиваем мир")), "missing fetch progress");
                check(stages.contains("Распаковываем мир/100"), "missing restore progress");
                compareWorlds(a, preview);
                check(Files.readString(preview.resolve("level.dat")).equals("checkpoint"), "published checkpoint");
                Files.move(remote, tmp.resolve("offline"));
                Files.writeString(a.resolve("level.dat"), "offline house");
                Files.writeString(a.resolve("data/demo_machines.dat"), "updated machine state");
                Files.delete(a.resolve("custom mod/.private"));
                try { left.recover(); throw new AssertionError("offline release"); }
                catch (IOException expected) { check(left.pending(), "durable retry"); }
                Files.move(tmp.resolve("offline"), remote);
                check(attempt(right).contains("Alex"), "offline lock");
            }
            try (var left = new Binding(tmp.resolve("a/gitcraft"), a);
                 var right = new Binding(tmp.resolve("b/gitcraft"), b)) {
                left.recover();
                right.open("Alex");
                compareWorlds(a, b);
                check(Files.readString(b.resolve("level.dat")).equals("offline house"), "final save");
                check(java.util.Arrays.equals(chunks, Files.readAllBytes(b.resolve("region/r.0.0.mca"))), "large region");
                check(!Files.exists(b.resolve("session.lock")), "session.lock transfer");
                right.recover();
                var start = new CountDownLatch(1);
                var pool = Executors.newFixedThreadPool(2);
                try {
                    var x = pool.submit(() -> { start.await(); return attempt(left); });
                    var y = pool.submit(() -> { start.await(); return attempt(right); });
                    start.countDown();
                    String s = x.get(), t = y.get();
                    check(s.equals("ok") ^ t.equals("ok"), "one winner: " + s + " / " + t);
                    check((s.equals("ok") ? t : s).contains("Alex"), "race must name winner");
                    Binding winner = s.equals("ok") ? left : right, other = winner == left ? right : left;
                    var held = other.inspect();
                    other.forceRelease(held);
                    other.open("Steve");
                    try { winner.checkpoint(winner == left ? a : b); throw new AssertionError("stale writer"); }
                    catch (IOException expected) { check(other.inspect().nick().equals("Steve"), "fenced writer"); }
                    Path oldWorld = winner == left ? a : b;
                    Files.writeString(oldWorld.resolve("only-on-old-device.txt"), "unsent");
                    try { winner.recover(); throw new AssertionError("manual takeover must preserve old changes"); }
                    catch (IOException expected) {
                        check(!winner.pending(), "conflicting save archived");
                        try (var dirs = Files.list(tmp.resolve(winner == left ? "a/gitcraft" : "b/gitcraft"))) {
                            check(dirs.filter(d -> d.getFileName().toString().startsWith("recovered-"))
                                    .anyMatch(d -> Files.exists(d.resolve("only-on-old-device.txt"))), "missing local copy");
                        }
                    }
                    other.recover();
                    winner.open("Alex");
                    check(!Files.exists(oldWorld.resolve("only-on-old-device.txt")), "stale world must not replace remote");
                    winner.recover();
                } finally { pool.shutdownNow(); }
            }
            // Simulate a host whose last successful push was 31 minutes ago.
            var oldClock = java.time.Clock.offset(java.time.Clock.systemUTC(), java.time.Duration.ofMinutes(-31));
            var oldHost = new WorldGit(tmp.resolve("old-cache"), remote.toString(), oldClock);
            var held = oldHost.update(oldHost.read(), "expired-session", "Offline", "", null);
            check(held.expired(), "lease did not expire");
            try (var next = new Binding(tmp.resolve("next-home"), tmp.resolve("next/world"))) {
                next.configure(remote.toString());
                next.open("Next");
                check(next.inspect().nick().equals("Next"), "expired host blocked takeover");
                boolean fenced = false;
                try { oldHost.renew("expired-session"); } catch (WorldGit.LeaseLost expected) { fenced = true; }
                check(fenced && next.inspect().nick().equals("Next"), "expired host reclaimed a new session");
                next.recover();
            }
            Path serverWorld = Files.createDirectories(tmp.resolve("server/world"));
            Path serverHome = tmp.resolve("server/gitcraft");
            Path existing = serverWorld.resolve("level.dat");
            Files.writeString(existing, "independent local world");
            try (var server = new Binding(serverHome, serverWorld)) {
                try {
                    server.openServer(remote.toString(), "Dedicated");
                    throw new AssertionError("an unbound local save was replaced");
                } catch (IOException expected) {
                    check(Files.readString(existing).equals("independent local world"), "local data lost");
                    check(!Files.exists(serverHome.resolve("binding.properties")), "failed setup pinned repository");
                }
            }
            Files.delete(existing);
            try (var server = new Binding(serverHome, serverWorld, dir -> { throw new IOException("bad level"); })) {
                try {
                    server.openServer(remote.toString(), "Dedicated");
                    throw new AssertionError("invalid level installed");
                } catch (IOException expected) {
                    check("bad level".equals(expected.getMessage()), "unexpected import error");
                    check(!oldHost.read().busy() && !server.pending(), "failed import kept lock");
                    check(Files.notExists(existing), "invalid level replaced local save");
                }
            }
            try (var server = new Binding(serverHome, serverWorld)) {
                check(server.openServer(remote.toString(), "Dedicated"), "failed to claim at startup");
                Files.writeString(existing, "partial startup");
                // Exit before SERVER_STARTED. The next launch has to recover the claim.
            }
            try (var server = new Binding(serverHome, serverWorld)) {
                check(server.openServer(remote.toString(), "Dedicated"), "startup recovery failed");
                check(Files.readString(existing).equals("offline house"), "published incomplete startup");
                server.serverStarted();
                check(Files.isRegularFile(existing), "missing imported server level");
                server.recover();
            }
            // Simulate a damaged local cache, including silent corruption with an unchanged size.
            Path cache = serverHome.resolve("cache/data");
            check(Files.notExists(cache), "unpacked cache retained after close");
            try (var server = new Binding(serverHome, serverWorld)) {
                server.inspect();
                try (var files = Files.list(cache)) {
                    for (Path chunk : files.toList()) {
                        byte[] bytes = Files.readAllBytes(chunk);
                        bytes[0] ^= 1;
                        Files.write(chunk, bytes);
                    }
                }
                check(server.openServer(remote.toString(), "Dedicated"), "cache repair failed");
                server.serverStarted();
                check(Files.readString(existing).equals("offline house"), "restored corrupt data");
                server.recover();
            }
            // Damage a cached chunk while the world is running. Publishing must use local world bytes.
            try (var server = new Binding(serverHome, serverWorld)) {
                server.open("Dedicated");
                try (var files = Files.list(cache)) {
                    for (Path chunk : files.toList()) Files.writeString(chunk, "bad");
                }
                server.recover();
            }
            try (var fresh = new Binding(tmp.resolve("fresh/home"), tmp.resolve("fresh/world"))) {
                fresh.configure(remote.toString());
                fresh.open("Verifier");
                compareWorlds(serverWorld, tmp.resolve("fresh/world"));
                fresh.recover();
            }
            var history=History.list(remote.toString(),1,null);
            check(history.entries().size()>=3,"history empty");
            var oldest=history.entries().get(history.entries().size()-1);
            try (var manager=new Binding(tmp.resolve("timeline"),tmp.resolve("timeline-world"))) {
                manager.configure(remote.toString());
                var backup=manager.rollback(history.head(),oldest.sha(),"Tester",DownloadProgress.NONE);
                check(Files.readString(backup.resolve("level.dat")).equals("offline house"),"rollback backup lost");
                try {
                    manager.rollback(history.head(),oldest.sha(),"Tester",DownloadProgress.NONE);
                    throw new AssertionError("accepted stale selection");
                } catch (IOException expected) {}
                manager.open("Tester");
                check(Files.readString(tmp.resolve("timeline-world/level.dat")).equals("initial"),"rollback failed");
                manager.recover();
                manager.detach();
                check(Files.exists(tmp.resolve("timeline-world/level.dat")) && Files.exists(backup),"detach erased data");
            }
            System.out.println("PASS: history, rollback, backup, stale selection and detach");
            Path worlds = tmp.resolve("profile/worlds");
            Path status = tmp.resolve("profile/status-123");
            Path profile = worlds.resolve(java.util.UUID.randomUUID().toString());
            try (var inUse = new Binding(profile, tmp.resolve("local"))) {
                Files.createDirectories(status.resolve("cache-objects"));
                Files.createFile(status.resolve("device.lock"));
                Files.createFile(status.resolve("binding.properties"));
                Files.writeString(status.resolve("cache-objects/pack"), "unused");
                Files.createDirectories(profile.resolve("cache"));
                Files.createDirectories(profile.resolve("cache-objects"));
                Files.writeString(profile.resolve("cache/live"), "active");
                for (String file : java.util.List.of("pending.properties", "recovered-123/level.dat", "previous-world/level.dat")) {
                    Files.createDirectories(profile.resolve(file).getParent());
                    Files.writeString(profile.resolve(file), "preserve");
                }
                CacheStorage.maintainClient(worlds);
                check(Files.notExists(status.resolve("cache-objects")), "legacy status cache retained");
                check(Files.exists(profile.resolve("cache/live")), "active cache evicted");
                Files.writeString(profile.resolve("cache-objects/pack"), "12345");
                CacheStorage.trim(profile, 4);
                check(Files.notExists(profile.resolve("cache-objects")), "cache budget ignored");
                for (String file : java.util.List.of("pending.properties", "recovered-123/level.dat", "previous-world/level.dat"))
                    check(Files.readString(profile.resolve(file)).equals("preserve"), "recovery data removed");
            }
            System.out.println("PASS: shallow sync, cache budget, cleanup, lock race, checkpoint, offline recovery, server import");
        } finally {
            // On Windows a pack from the in-process bare remote can still be open.
            org.eclipse.jgit.lib.RepositoryCache.clear();
            for (int attempt = 0; ; attempt++) {
                try {
                    Disk.delete(tmp);
                    break;
                } catch (java.nio.file.FileSystemException busy) {
                    if (attempt == 5) throw busy;
                    Thread.sleep(80L << attempt);
                }
            }
        }
    }
}

