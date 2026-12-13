package dev.gitcraft.core;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;

final class Snapshot {
    private static final int CHUNK = 8 * 1024 * 1024;
    private static final int MAGIC = 0x47435731;

    private static String hash(byte[] bytes, int size) {
        try {
            var md = MessageDigest.getInstance("SHA-256");
            md.update(bytes, 0, size);
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    private static void validate(String key) throws IOException {
        for (String part : key.split("/", -1)) {
            if (part.isBlank() || part.endsWith(".") || part.endsWith(" ") || part.equalsIgnoreCase(".git")
                    || part.matches(".*[\\\\:<>\"|?*\\p{Cntrl}].*")
                    || part.matches("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?"))
                throw new IOException("Недопустимый путь в мире: " + key);
        }
        if (key.equalsIgnoreCase("session.lock")) throw new IOException("Недопустимый файл блокировки");
    }

    private static boolean sameChunk(Path chunk, byte[] bytes, int size, byte[] cached) throws IOException {
        if (!Files.isRegularFile(chunk, LinkOption.NOFOLLOW_LINKS) || Files.size(chunk) != size) return false;
        try (var in = Files.newInputStream(chunk)) {
            return in.readNBytes(cached, 0, size) == size && Arrays.equals(bytes, 0, size, cached, 0, size);
        }
    }

    record Packed(long bytes, Map<String, org.eclipse.jgit.lib.ObjectId> blobs) {}

    static Packed pack(Path world, Path repo) throws IOException {
        long total = 0;
        var blobs = new HashMap<String, org.eclipse.jgit.lib.ObjectId>();
        var formatter = new org.eclipse.jgit.lib.ObjectInserter.Formatter();
        if (!Files.isRegularFile(world.resolve("level.dat"), LinkOption.NOFOLLOW_LINKS))
            throw new IOException("В папке мира отсутствует level.dat");
        Path data = Files.createDirectories(repo.resolve("data"));
        var used = new HashSet<String>();
        byte[] buffer = new byte[CHUNK];
        byte[] cached = new byte[CHUNK];
        try (var entries = Files.walk(world);
             var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(repo.resolve("manifest"))))) {
            out.writeInt(MAGIC);
            for (Path path : entries.sorted().toList()) {
                if (path.equals(world) || path.equals(world.resolve("session.lock"))) continue;
                String key = world.relativize(path).toString().replace(File.separatorChar, '/');
                validate(key);
                if (Files.isSymbolicLink(path)) throw new IOException("Ссылка в мире: " + key);
                boolean dir = Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS);
                out.writeByte(dir ? 1 : 2);
                out.writeUTF(key);
                if (dir) continue;
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Особый файл: " + key);
                try (var in = Files.newInputStream(path)) {
                    int size;
                    while ((size = in.readNBytes(buffer, 0, CHUNK)) > 0) {
                        total += size;
                        String id = hash(buffer, size);
                        if (!blobs.containsKey(id))
                            blobs.put(id, formatter.idFor(org.eclipse.jgit.lib.Constants.OBJ_BLOB,buffer,0,size));
                        out.writeUTF(id);
                        Path chunk = data.resolve(id);
                        if (used.add(id) && !sameChunk(chunk, buffer, size, cached)) {
                            Path tmp = Files.createTempFile(repo.getParent(), "chunk", ".tmp");
                            try {
                                try (var file = Files.newOutputStream(tmp)) { file.write(buffer, 0, size); }
                                Files.move(tmp, chunk, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                            } finally { Files.deleteIfExists(tmp); }
                        }
                    }
                    out.writeUTF("");
                }
            }
            out.writeByte(0);
        }
        try (var files = Files.list(data)) {
            for (Path p : files.toList()) if (!used.contains(p.getFileName().toString())) Files.delete(p);
        }
        return new Packed(total,blobs);
    }

    interface Repair {
        byte[] read(String id, int limit) throws IOException;
    }

    private static byte[] readChunk(Path path, String id, Repair repair) throws IOException {
        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && Files.size(path) <= CHUNK) {
            byte[] bytes = Files.readAllBytes(path);
            if (hash(bytes, bytes.length).equals(id)) return bytes;
        }
        byte[] bytes = repair.read(id, CHUNK);
        if (!hash(bytes, bytes.length).equals(id)) throw new IOException("Повреждён блок мира " + id);
        // Keep the cache replaceable even if a repair is interrupted.
        Path tmp = Files.createTempFile(path.getParent().getParent(), "repair-", ".tmp");
        try {
            Files.write(tmp, bytes);
            Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
        return bytes;
    }

    static void unpack(Path repo, Path empty, DownloadProgress progress, Repair repair) throws IOException {
        long size = Files.size(repo.resolve("manifest"));
        int lastPercent = -1;
        progress.show("Распаковываем мир", 0);
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(repo.resolve("manifest"))))) {
            if (in.readInt() != MAGIC) throw new IOException("Неизвестный формат мира");
            int type;
            while ((type = in.readUnsignedByte()) != 0) {
                String key = in.readUTF();
                validate(key);
                Path dest = empty.resolve(key).normalize();
                if (!dest.startsWith(empty)) throw new IOException("Недопустимый путь");
                if (type == 1) { Files.createDirectory(dest); continue; }
                if (type != 2) throw new IOException("Повреждён список файлов мира");
                try (var out = Files.newOutputStream(dest, StandardOpenOption.CREATE_NEW)) {
                    String id;
                    while (!(id = in.readUTF()).isEmpty()) {
                        if (!id.matches("[0-9a-f]{64}")) throw new IOException("Некорректный блок мира");
                        Path p = repo.resolve("data").resolve(id);
                        out.write(readChunk(p, id, repair));
                        int percent = size <= Integer.MAX_VALUE ? (int)((size - in.available()) * 100 / size) : -1;
                        if (percent != lastPercent) {
                            progress.show("Распаковываем мир", percent);
                            lastPercent = percent;
                        }
                    }
                }
            }
            if (in.read() != -1 || !Files.isRegularFile(empty.resolve("level.dat")))
                throw new IOException("Неполное сохранение мира");
            progress.show("Распаковываем мир", 100);
        }
    }
}

