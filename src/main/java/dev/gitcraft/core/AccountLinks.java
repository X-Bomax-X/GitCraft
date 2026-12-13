package dev.gitcraft.core;

import com.mojang.authlib.GameProfile;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Uuids;
import net.minecraft.util.WorldSavePath;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Storage aliases only. Never change authentication, network UUIDs or operator checks. */
public final class AccountLinks {
    private final Map<UUID, UUID> aliases = new HashMap<>();
    private static final Map<MinecraftServer, AccountLinks> worlds = Collections.synchronizedMap(new WeakHashMap<>());

    public static AccountLinks of(MinecraftServer server) {
        return worlds.computeIfAbsent(server, ignored -> new AccountLinks());
    }

    public static UUID storage(PlayerEntity player) {
        var links = worlds.get(player.getServer());
        return links == null ? player.getUuid() : links.id(player.getUuid());
    }

    UUID id(UUID login) { return aliases.getOrDefault(login, login); }

    private static boolean saved(MinecraftServer server, Path world, UUID id) {
        var embedded = server.getSaveProperties().getPlayerData();
        return Files.exists(world.resolve("playerdata/" + id + ".dat"))
                || Files.exists(world.resolve("playerdata/" + id + ".dat_old"))
                || embedded != null && embedded.containsUuid("UUID") && embedded.getUuid("UUID").equals(id);
    }

    private static UUID lookup(Properties names, String key) throws IOException {
        String value = names.getProperty(key);
        if (value == null) return null;
        try { return UUID.fromString(value); }
        catch (IllegalArgumentException e) { throw new IOException("Повреждена привязка игрока " + key, e); }
    }

    public void join(MinecraftServer server, PlayerSaves saves, GameProfile profile,
                     boolean local, boolean authenticated) throws IOException {
        if (!Options.merge) {
            saves.prepare(server, Uuids.getUuidFromProfile(profile));
            return;
        }
        Path world = server.getSavePath(WorldSavePath.ROOT).normalize();
        Path index = world.resolve("gitcraft/lan-accounts.properties");
        Properties names = Files.exists(index) ? Disk.read(index) : new Properties();
        String name = profile.getName();
        String key = name.toLowerCase(Locale.ROOT);
        UUID login = Uuids.getUuidFromProfile(profile);
        UUID standard = Uuids.getOfflinePlayerUuid(name);
        UUID licensed = lookup(names, key);
        UUID offline = lookup(names, "offline/" + key);
        if (offline == null) offline = standard;
        boolean verified = authenticated && !login.equals(standard);
        if (verified && licensed != null && !licensed.equals(login))
            throw new IOException("Этот ник привязан к другому аккаунту. Проверьте UUID у владельца мира.");
        if (verified) {
            for (String other : names.stringPropertyNames())
                if (!other.contains("/") && !other.equals(key) && login.toString().equals(names.getProperty(other)))
                    throw new IOException("Этот UUID уже привязан к другому нику: " + other);
            licensed = login;
        }
        if (!verified && !local && !login.equals(standard))
            throw new IOException("Неизвестный тип профиля. Нужна проверка аккаунта.");

        if (!saved(server, world, offline)) {
            if (!offline.equals(standard) && saved(server, world, standard)) offline = standard;
            else if (!verified && local && !login.equals(licensed)) offline = login;
        }
        UUID target = licensed == null ? offline : licensed;
        for (var player : server.getPlayerManager().getPlayerList()) {
            if (player.getGameProfile().getName().equalsIgnoreCase(name) || id(player.getUuid()).equals(target))
                throw new IOException("Игрок уже использует это сохранение.");
        }
        boolean importing = licensed != null && !offline.equals(target) && !saved(server, world, target)
                && !PlayerSaves.hasBackup(server, world, target)
                && (saved(server, world, offline) || PlayerSaves.hasBackup(server, world, offline));
        if (importing) {
            saves.prepare(server, offline);
            migrate(world, offline, target);
        }
        saves.prepare(server, target);
        boolean changed = !offline.toString().equals(names.getProperty("offline/" + key));
        names.setProperty("offline/" + key, offline.toString());
        if (verified && !login.toString().equals(names.getProperty(key))) {
            names.setProperty(key, login.toString());
            changed = true;
        }
        if (changed) Disk.write(index, names);
        aliases.put(login, target);
    }

    // Publish the player file last. A retry after interruption can reuse the JSON copies.
    static void migrate(Path world, UUID from, UUID to) throws IOException {
        Path dir = world.resolve("playerdata");
        Path target = dir.resolve(to + ".dat");
        if (Files.exists(target) || Files.exists(dir.resolve(to + ".dat_old")))
            throw new IOException("Лицензионное сохранение уже существует");
        var data = NbtIo.readCompressed(dir.resolve(from + ".dat").toFile());
        if (data.containsUuid("UUID") && !from.equals(data.getUuid("UUID")))
            throw new IOException("UUID исходного сохранения не совпадает");
        data.putUuid("UUID", to);
        Path tmp = Files.createTempFile(dir, "gitcraft-migrate-", ".tmp");
        try {
            NbtIo.writeCompressed(data, tmp.toFile());
            for (String folder : List.of("stats", "advancements")) {
                Path source = world.resolve(folder + "/" + from + ".json");
                Path dest = world.resolve(folder + "/" + to + ".json");
                if (!Files.isRegularFile(source) || Files.exists(dest)) continue;
                Path part = Files.createTempFile(dest.getParent(), "gitcraft-migrate-", ".tmp");
                try {
                    Files.copy(source, part, StandardCopyOption.REPLACE_EXISTING);
                    Files.move(part, dest);
                } finally { Files.deleteIfExists(part); }
            }
            Files.move(tmp, target);
        } finally { Files.deleteIfExists(tmp); }
    }
}
