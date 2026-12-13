package dev.gitcraft.core;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.dircache.*;
import org.eclipse.jgit.lib.*;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.transport.*;
import org.eclipse.jgit.treewalk.TreeWalk;

/** The lease and snapshot are published by a single compare-and-swap push. */
public final class WorldGit {
    static final String BRANCH = "refs/heads/gitcraft-world-v1";
    public record Head(String sha, String owner, String nick, String finished, long expires, Properties info) {
        public Head(String sha,String owner,String nick,String finished,long expires) {
            this(sha,owner,nick,finished,expires,new Properties());
        }
        public long value(String key) {
            try { return Math.max(0,Long.parseLong(info.getProperty(key,"0"))); }
            catch (NumberFormatException e) { return 0; }
        }
        public boolean expired() { return busy() && expires > 0 && System.currentTimeMillis() >= expires; }
        public boolean busy() { return !owner.isEmpty(); }
    }
    public interface Login { String token() throws IOException; }
    public static volatile Login login = () -> { throw new IOException("Откройте GitCraft → Подключить GitHub"); };
    private final Path cache, database;
    private final String origin;
    private final java.time.Clock clock;
    private Head lastPush;
    DownloadProgress upload = DownloadProgress.NONE;
    String actor;
    private ObjectId loadedTree;
    Head latest() { return lastPush; }
    static void space(Path location,long bytes) throws IOException {
        long free = Files.getFileStore(location).getUsableSpace();
        if (bytes < 0 || bytes > Long.MAX_VALUE/2) throw new IOException("Invalid snapshot size");
        if (free < 64L*1024*1024 + bytes)
            throw new IOException("Недостаточно места на диске. Свободно "+(free>>20)+" MiB, требуется "+(64+(bytes>>20))+" MiB");
    }

    public WorldGit(Path cache, String origin) throws IOException {
        this(cache, origin, java.time.Clock.systemUTC());
    }

    WorldGit(Path cache, String origin, java.time.Clock clock) throws IOException {
        this.clock = clock;
        this.cache = Files.createDirectories(cache);
        this.database = cache.resolveSibling(cache.getFileName() + "-objects");
        this.origin = origin;
        try (Git init = Git.init().setBare(true).setDirectory(database.toFile()).call()) { }
        catch (GitAPIException e) { throw new IOException("Ошибка локальной базы Git", e); }
    }

    private CredentialsProvider credentials() throws IOException {
        if (origin.matches("https://github\\.com/[A-Za-z0-9-]+/[A-Za-z0-9_.-]+\\.git")) {
            return new UsernamePasswordCredentialsProvider("x-access-token", login.token()) {
                @Override public boolean get(URIish uri, CredentialItem... items) {
                    if (!"https".equals(uri.getScheme()) || !"github.com".equalsIgnoreCase(uri.getHost())
                            || uri.getPort() > 0 && uri.getPort() != 443) return false;
                    return super.get(uri, items);
                }
            };
        }
        if (origin.contains("://")) throw new IOException("Недопустимый адрес репозитория");
        if (Path.of(origin).isAbsolute()) return null; // Local repository, including offline verification.
        throw new IOException("Недопустимый адрес репозитория");
    }

    /** Cheap size/owner hint for GitHub. The Git ref and CAS remain authoritative. */
    Head preview() throws IOException {
        if (!origin.matches("https://github[.]com/[A-Za-z0-9-]+/[A-Za-z0-9_.-]+[.]git")) return null;
        var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create("https://api.github.com/repos/"
                +origin.substring("https://github.com/".length(),origin.length()-4)+"/contents/state?ref=gitcraft-world-v1"))
                .header("User-Agent","GitCraft/1.0").header("Authorization","Bearer "+login.token())
                .timeout(java.time.Duration.ofSeconds(8)).build();
        var pending=java.net.http.HttpClient.newHttpClient().sendAsync(request,java.net.http.HttpResponse.BodyHandlers.ofString());
        try {
            var response=pending.get(8,java.util.concurrent.TimeUnit.SECONDS);
            if (response.statusCode()!=200) return null;
            var content=com.google.gson.JsonParser.parseString(response.body()).getAsJsonObject().get("content").getAsString();
            var props=new Properties();
            props.load(new ByteArrayInputStream(Base64.getMimeDecoder().decode(content)));
            if (!"1".equals(props.getProperty("format"))) return null;
            return new Head("",props.getProperty("owner",""),props.getProperty("nick",""),"",
                Long.parseLong(props.getProperty("expires","0")),props);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IOException(stopped);
        } catch (Exception unavailable) { return null; }
        finally { pending.cancel(true); }
    }

    public Head read() throws IOException { return read(DownloadProgress.NONE); }

    Head read(DownloadProgress progress) throws IOException {
        return fetch(null, progress);
    }

    Head fetch(String revision, DownloadProgress progress) throws IOException {
        if (revision != null && !revision.matches("[0-9a-f]{40}")) throw new IOException("Invalid commit ID");
        space(cache,0);
        for (int attempt=0;;attempt++) {
            try { return fetchOnce(revision,progress); }
            catch (GitAPIException e) {
                if (!Options.retry || attempt>=2 || !(e instanceof org.eclipse.jgit.api.errors.TransportException))
                    throw new IOException("Не удалось получить мир: " + e.getMessage(), e);
                progress.show("Retry "+(attempt+1)+"/2",-1);
                try { Thread.sleep(1000L << attempt); }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); throw new IOException(stopped); }
            }
        }
    }

    private Head fetchOnce(String revision, DownloadProgress progress) throws IOException, GitAPIException {
        try (Git git = Git.open(database.toFile())) {
            var auth = credentials();
            String wanted = revision;
            if (wanted == null) {
                var refs = git.lsRemote().setRemote(origin).setHeads(true).setCredentialsProvider(auth).setTimeout(30).call();
                var advertised = refs.stream().filter(r -> BRANCH.equals(r.getName())).findFirst();
                if (advertised.isEmpty()) return new Head("", "", "", "", 0);
                wanted = advertised.get().getObjectId().name();
            }
            String local = "refs/gitcraft/fetched";
            if (!ObjectId.fromString(wanted).equals(git.getRepository().resolve(local)))
                git.fetch().setDepth(1).setRemote(origin).setRefSpecs(new RefSpec("+" + (revision==null ? BRANCH : revision) + ":" + local))
                    .setProgressMonitor(progress.monitor()).setTagOpt(TagOpt.NO_TAGS).setTimeout(120).setCredentialsProvider(auth).call();
            progress.show("Проверяем файлы мира", -1);
            var repo = git.getRepository();
            ObjectId id = revision==null ? repo.resolve(local) : ObjectId.fromString(revision);
            if (id==null || revision!=null && !revision.equals(id.name())) throw new IOException("Версия недоступна");
            Set<String> data = new HashSet<>();
            boolean stateFound = false, manifestFound = false;
            try (RevWalk rev = new RevWalk(repo); TreeWalk walk = new TreeWalk(repo)) {
                loadedTree = rev.parseCommit(id).getTree().copy();
                walk.addTree(loadedTree);
                walk.setRecursive(true);
                while (walk.next()) {
                    String path = walk.getPathString();
                    if (!FileMode.REGULAR_FILE.equals(walk.getFileMode(0)) || !path.matches("state|manifest|data/[a-f0-9]{64}"))
                        throw new IOException("Ветка содержит неизвестные файлы");
                    stateFound |= path.equals("state");
                    manifestFound |= path.equals("manifest");
                    Path dest = cache.resolve(path);
                    if (path.startsWith("data/")) {
                        data.add(path.substring(5));
                        if (Files.isRegularFile(dest)) continue;
                    }
                    Files.createDirectories(dest.getParent());
                    Path tmp = Files.createTempFile(cache.getParent(), "fetch-", ".tmp");
                    try {
                        try (var out = Files.newOutputStream(tmp)) { repo.open(walk.getObjectId(0)).copyTo(out); }
                        Files.move(tmp, dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    } finally { Files.deleteIfExists(tmp); }
                }
            }
            if (!stateFound || !manifestFound) throw new IOException("Неполное сохранение GitCraft");
            if (Files.isDirectory(cache.resolve("data"))) try (var files = Files.list(cache.resolve("data"))) {
                for (Path file : files.toList()) if (!data.contains(file.getFileName().toString())) Files.delete(file);
            }
            var p = Disk.read(cache.resolve("state"));
            if (!"1".equals(p.getProperty("format")) || !p.containsKey("owner") || !p.containsKey("nick"))
                throw new IOException("Неверное состояние GitCraft");
            return new Head(id.name(), p.getProperty("owner"), p.getProperty("nick"), p.getProperty("finished", ""), Long.parseLong(p.getProperty("expires", "0")),p);
        }
    }

    public static final class LeaseLost extends IOException {
        LeaseLost() { super("Блокировка уже снята или передана"); }
    }

    void renew(String token) throws IOException {
        var current = lastPush != null ? lastPush : read();
        if (!token.equals(current.owner())) throw new LeaseLost();
        try {
            update(current, token, current.nick(), current.finished(), null);
        } catch (IOException failure) {
            // A rejected or unacknowledged push can mean either a takeover or a lost connection.
            if (!token.equals(read().owner())) throw new LeaseLost();
            throw failure;
        }
    }

    public void restore(Path empty) throws IOException { restore(empty, DownloadProgress.NONE); }

    void restore(Path empty, DownloadProgress progress) throws IOException {
        try (Git git = Git.open(database.toFile())) {
            Repository repo = git.getRepository();
            ObjectId tree = loadedTree;
            if (tree == null) throw new IOException("Отсутствует загруженная версия мира");
            Snapshot.unpack(cache, empty, progress, (id, limit) -> {
                try (TreeWalk entry = TreeWalk.forPath(repo, "data/" + id, tree)) {
                    if (entry == null) throw new IOException("Отсутствует блок мира " + id);
                    return repo.open(entry.getObjectId(0), Constants.OBJ_BLOB).getBytes(limit);
                }
            });
        }
    }

    public Head update(Head previous, String owner, String nick, String finished, Path snapshot) throws IOException {
        lastPush = null;
        Snapshot.Packed packed = null;
        if (snapshot != null) {
            upload.show("Packing",0);
            packed = Snapshot.pack(snapshot,cache);
            upload.show("Index",35);
        }
        var state = new Properties();
        state.putAll(previous.info());
        long now = clock.millis();
        long expires = owner.isEmpty() ? 0 : now + java.util.concurrent.TimeUnit.MINUTES.toMillis(Options.lease);
        boolean claim = !owner.isEmpty() && !owner.equals(previous.owner());
        long since = claim ? now : previous.value("since");
        if (claim) {
            state.setProperty("since",""+now);
            state.setProperty("sessions",""+(previous.value("sessions")+1));
        }
        String user = actor != null ? actor : !nick.isEmpty() ? nick : previous.nick();
        actor = null;
        long duration = since == 0 ? 0 : Math.max(0,(now-since)/1000);
        if (packed != null) {
            state.setProperty("size",""+packed.bytes());
            state.setProperty("last",user);
            state.setProperty("saved",""+now);
            state.setProperty("saves",""+(previous.value("saves")+1));
            if (previous.value("created")==0) state.setProperty("created",""+now);
        }
        if (owner.isEmpty()) state.remove("since");
        state.setProperty("expires", Long.toString(expires));
        state.setProperty("format","1");
        state.setProperty("owner",owner);
        state.setProperty("nick",nick);
        state.setProperty("finished",finished);
        Disk.write(cache.resolve("state"), state);
        try (Git git = Git.open(database.toFile()); var objects = git.getRepository().newObjectInserter()) {
            var index = DirCache.newInCore();
            if (snapshot == null) {
                try (var reader = git.getRepository().newObjectReader(); var walk = new RevWalk(reader)) {
                    index = DirCache.read(reader, walk.parseCommit(ObjectId.fromString(previous.sha())).getTree());
                    var stateEntry = index.getEntry("state");
                    if (stateEntry == null) throw new IOException("Отсутствует состояние мира");
                    stateEntry.setObjectId(objects.insert(Constants.OBJ_BLOB, Files.readAllBytes(cache.resolve("state"))));
                }
            } else {
                long changed = 0;
                var builder = index.builder();
                var paths = new ArrayList<>(List.of("manifest","state"));
                if (Files.isDirectory(cache.resolve("data"))) try (var files = Files.list(cache.resolve("data"))) {
                    for (Path p : files.toList()) paths.add("data/" + p.getFileName());
                }
                Collections.sort(paths);
                for (String path : paths) {
                    var entry = new DirCacheEntry(path);
                    entry.setFileMode(FileMode.REGULAR_FILE);
                    Path file = cache.resolve(path);
                    ObjectId known = path.startsWith("data/") ? packed.blobs().get(path.substring(5)) : null;
                    if (known != null && git.getRepository().getObjectDatabase().has(known)) {
                        entry.setObjectId(known);
                    } else {
                        if (known != null) changed += Files.size(file);
                        try (var in = Files.newInputStream(file)) {
                            ObjectId blob = objects.insert(Constants.OBJ_BLOB, Files.size(file), in);
                            if (known!=null && !blob.equals(known)) throw new IOException("Блок изменился при упаковке");
                            entry.setObjectId(blob);
                        }
                    }
                    builder.add(entry);
                }
                builder.finish();
                state.setProperty("changed",""+(previous.value("changed")+changed));
                Disk.write(cache.resolve("state"),state);
                index.getEntry("state").setObjectId(objects.insert(Constants.OBJ_BLOB,Files.readAllBytes(cache.resolve("state"))));
                upload.show("Upload",55);
            }
            var commit = new CommitBuilder();
            commit.setTreeId(index.writeTree(objects));
            if (!previous.sha.isEmpty()) commit.setParentId(ObjectId.fromString(previous.sha));
            var author = new PersonIdent("GitCraft","gitcraft@localhost");
            commit.setAuthor(author);
            commit.setCommitter(author);
            commit.setMessage(snapshot == null ? "GitCraft: lock" :
                    "GitCraft save | "+user.replaceAll("[|\\p{Cntrl}]","_")+" | "+duration+" | "+packed.bytes());
            ObjectId id = objects.insert(commit);
            objects.flush();
            var expected = previous.sha.isEmpty() ? ObjectId.zeroId() : ObjectId.fromString(previous.sha);
            try (Transport transport = Transport.open(git.getRepository(), new URIish(origin))) {
                transport.setCredentialsProvider(credentials());
                transport.setTimeout(120);
                var change = new RemoteRefUpdate(git.getRepository(), id.name(), BRANCH, false, null, expected);
                DownloadProgress progress = (stage,percent) -> upload.show("Upload", 55+Math.max(0,percent)*44/100);
                transport.push(snapshot==null ? NullProgressMonitor.INSTANCE : progress.monitor(), List.of(change));
                if (change.getStatus() != RemoteRefUpdate.Status.OK)
                    throw new IOException("Git не подтвердил запись: " + change.getStatus());
            } catch (java.net.URISyntaxException e) { throw new IOException("Неверный адрес репозитория", e); }
            lastPush = new Head(id.name(), owner, nick, finished, expires, state);
            if (snapshot!=null) upload.show("Done",100);
            // A successful push already stored this tree locally. Do not fetch it again.
            try {
                RefUpdate local = git.getRepository().updateRef("refs/gitcraft/fetched");
                local.setNewObjectId(id);
                local.disableRefLog();
                local.forceUpdate();
            } catch (IOException ignored) { /* read() will refetch if necessary. */ }
            return lastPush;
        }
    }
}
