package dev.gitcraft.server;

import dev.gitcraft.core.WorldGit;
import net.fabricmc.loader.api.FabricLoader;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

record ServerConfig(String origin, String name, int minutes) {
    private static final String FILE = "gitcraft-server.properties";

    static Path template() throws IOException {
        Path config = FabricLoader.getInstance().getConfigDir().resolve(FILE);
        if (Files.notExists(config)) {
            Files.createDirectories(config.getParent());
            try (var in = ServerConfig.class.getResourceAsStream("/" + FILE)) {
                Files.copy(in, config);
            }
        }
        return config;
    }

    static ServerConfig load(Path world, Path home) throws IOException {
        Path file = template();
        var values = new Properties();
        try (var reader = Files.newBufferedReader(file)) {
            reader.mark(1);
            if (reader.read() != 0xfeff) reader.reset();
            values.load(reader);
        }
        dev.gitcraft.core.Options.apply(values);
        String repo = values.getProperty("repository", "").strip();
        String name = values.getProperty("server-name", "Fabric Server").strip();
        if (name.isBlank() || name.length() > 64 || name.chars().anyMatch(Character::isISOControl))
            throw new IOException("Проверьте server-name в " + file);
        int minutes = dev.gitcraft.core.Options.minutes;

        // A local bare repository can also be used for offline deployments and verification.
        if (repo.startsWith("file:///")) {
            Path local = Path.of(URI.create(repo)).toRealPath();
            if (local.startsWith(world) || world.startsWith(local) || local.startsWith(home)
                    || !Files.isRegularFile(local.resolve("HEAD")))
                throw new IOException("Нужен отдельный локальный bare-репозиторий");
            return new ServerConfig(local.toString(), name, minutes);
        }
        if (!repo.matches("[A-Za-z0-9-]+/[A-Za-z0-9_.-]+") || repo.endsWith("/.") || repo.endsWith("/.."))
            throw new IOException("Укажите repository=владелец/репозиторий в " + file);
        String token = values.getProperty("token", "").strip();
        if (token.isEmpty()) token = System.getenv("GITCRAFT_TOKEN");
        if (token == null || token.isBlank()) throw new IOException("Заполните token в " + file + " или GITCRAFT_TOKEN");
        String credential = token.strip();
        WorldGit.login = () -> credential;
        return new ServerConfig("https://github.com/" + repo + ".git", name, minutes);
    }
}
