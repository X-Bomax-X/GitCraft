package dev.gitcraft.core;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

public final class Disk {
    private Disk() {}

    public static Properties read(Path path) throws IOException {
        var p = new Properties();
        try (var in = Files.newInputStream(path)) { p.load(in); }
        return p;
    }

    public static void write(Path path, Properties p) throws IOException {
        Files.createDirectories(path.getParent());
        Path tmp = Files.createTempFile(path.getParent(), "write-", ".tmp");
        try {
            try (var out = new FileOutputStream(tmp.toFile())) {
                p.store(out, "GitCraft");
                out.getFD().sync();
            }
            Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
    }

    public static void delete(Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return;
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes a) throws IOException {
                try {
                    Files.delete(file);
                } catch (AccessDeniedException e) {
                    if (!a.isRegularFile() || !file.toFile().setWritable(true)) throw e;
                    Files.delete(file);
                }
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    public static void copyWorld(Path from, Path to) throws IOException {
        Files.walkFileTree(from, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes a) throws IOException {
                Files.createDirectories(to.resolve(from.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes a) throws IOException {
                if (!a.isRegularFile() || a.isSymbolicLink()) throw new IOException("Ссылка или особый файл: " + file);
                if (!file.equals(from.resolve("session.lock"))) Files.copy(file, to.resolve(from.relativize(file)));
                return FileVisitResult.CONTINUE;
            }
        });
    }
}

