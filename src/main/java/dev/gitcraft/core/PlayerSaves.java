package dev.gitcraft.core;

import net.minecraft.SharedConstants;
import net.minecraft.datafixer.DataFixTypes;
import net.minecraft.nbt.*;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import java.io.IOException;
import java.nio.file.*;
import java.util.UUID;

/** Prepare the UUID file before vanilla admits the player and starts saving over it. */
public final class PlayerSaves {
    public static final String SAVE_ORDER = "gitcraft:save_order";
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("GitCraft");
    private final java.util.Map<UUID, Long> orders = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.function.Consumer<String> report;

    public PlayerSaves(java.util.function.Consumer<String> report) {
        this.report = report;
    }

    public void stamp(UUID id, NbtCompound data) {
        data.putLong(SAVE_ORDER, orders.merge(id, 1L, Math::addExact));
    }

    public void prepare(MinecraftServer server, UUID joining) throws IOException {
        Path world = server.getSavePath(WorldSavePath.ROOT).normalize();
        NbtCompound embedded = server.getSaveProperties().getPlayerData();
        if (embedded != null && embedded.containsUuid("UUID")) {
            UUID lastHost = embedded.getUuid("UUID");
            // Some imported singleplayer worlds have their owner's only copy in level.dat.
            if (!lastHost.equals(joining)) resolve(server, world, lastHost, embedded, false);
        }
        resolve(server, world, joining, embedded, true);
    }

    private void resolve(MinecraftServer server, Path world, UUID id, NbtCompound embedded,
                                boolean joining) throws IOException {
        Path dir = world.resolve("playerdata");
        Path primary = dir.resolve(id + ".dat");
        Path backup = dir.resolve(id + ".dat_old");
        NbtCompound record = readPlayer(server, primary, id);
        boolean ownEmbedded = matches(embedded, id) && valid(embedded, id);
        if (record != null && (!ownEmbedded || order(embedded) <= order(record))) {
            if (joining) checkWorlds(server, record);
            orders.merge(id, order(record), Math::max);
            return;
        }

        String source = "level.dat";
        if (ownEmbedded) record = embedded;
        NbtCompound previous = readPlayer(server, backup, id);
        if (previous != null && (record == null || order(previous) > order(record))) {
            source = backup.getFileName().toString();
            record = previous;
        }
        boolean known = !Files.notExists(primary) || !Files.notExists(backup) || matches(embedded, id)
                || Files.exists(world.resolve("stats/" + id + ".json"))
                || Files.exists(world.resolve("advancements/" + id + ".json"));
        NbtCompound old = readOldHost(server, world.resolve("level.dat_old"));
        if (matches(old, id)) {
            known = true;
            if (valid(old, id) && (record == null || order(old) > order(record))) {
                record = old;
                source = "level.dat_old";
            }
        }
        if (record == null) {
            if (known) throw new IOException("Не удалось восстановить позицию игрока " + id
                    + ". Вход остановлен. Проверьте резервную копию мира.");
            LOG.info("В мире нет сохранённой записи для UUID {}. Первый вход в этот мир.", id);
            return;
        }
        orders.merge(id, order(record), Math::max);
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, "gitcraft-player-", ".tmp");
        try {
            NbtCompound restored = record.copy();
            restored.putInt("DataVersion", SharedConstants.getGameVersion().getSaveVersion().getId());
            NbtIo.writeCompressed(restored, tmp.toFile());
            if (Files.exists(primary)) Files.copy(primary, dir.resolve(id + ".before-recovery-" + UUID.randomUUID()));
            Files.move(tmp, primary, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
        report.accept("Восстановлены данные игрока " + id + " из " + source);
        // Keep the recovered record even if this installation lacks its dimension.
        // Vanilla may rotate level.dat_old when the integrated server shuts down.
        if (joining) checkWorlds(server, record);
    }

    private static long order(NbtCompound data) {
        long sequence = data.getLong(SAVE_ORDER);
        return sequence >= 0 && sequence < Long.MAX_VALUE / 2 ? sequence : 0;
    }

    static boolean hasBackup(MinecraftServer server, Path world, UUID id) {
        return matches(readOldHost(server, world.resolve("level.dat_old")), id);
    }

    private static NbtCompound readOldHost(MinecraftServer server, Path path) {
        if (!Files.isRegularFile(path)) return null;
        try {
            NbtCompound data = NbtIo.readCompressed(path.toFile()).getCompound("Data");
            if (data.contains("Player", NbtElement.COMPOUND_TYPE))
                return upgrade(server, data.getCompound("Player"), NbtHelper.getDataVersion(data, -1));
        } catch (IOException | RuntimeException e) { LOG.warn("Ошибка чтения {}", path, e); }
        return null;
    }

    private static NbtCompound readPlayer(MinecraftServer server, Path path, UUID id) throws IOException {
        if (Files.notExists(path)) return null;
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Недоступен файл игрока: " + path.getFileName());
        try {
            NbtCompound raw = NbtIo.readCompressed(path.toFile());
            NbtCompound data = upgrade(server, raw, NbtHelper.getDataVersion(raw, -1));
            if (valid(data, id)) return data;
            LOG.warn("Некорректная запись игрока {}", path);
        } catch (IOException | RuntimeException e) { LOG.warn("Ошибка чтения {}", path, e); }
        return null;
    }

    private static NbtCompound upgrade(MinecraftServer server, NbtCompound data, int version) {
        return DataFixTypes.PLAYER.update(server.getDataFixer(), data, version);
    }

    private static boolean matches(NbtCompound data, UUID id) {
        return data != null && data.containsUuid("UUID") && id.equals(data.getUuid("UUID"));
    }

    private static boolean valid(NbtCompound data, UUID id) {
        if (data.contains("UUID") && !matches(data, id)) return false;
        NbtList pos = data.getList("Pos", NbtElement.DOUBLE_TYPE);
        if (pos.size() != 3 || !Double.isFinite(pos.getDouble(0)) || !Double.isFinite(pos.getDouble(1))
                || !Double.isFinite(pos.getDouble(2)) || !validDimension(data.getString("Dimension"))) return false;
        boolean hasSpawn = data.contains("SpawnX") || data.contains("SpawnY") || data.contains("SpawnZ");
        return !hasSpawn || (data.contains("SpawnX", NbtElement.INT_TYPE) && data.contains("SpawnY", NbtElement.INT_TYPE)
                && data.contains("SpawnZ", NbtElement.INT_TYPE)
                && (!data.contains("SpawnDimension") || validDimension(data.getString("SpawnDimension"))));
    }

    private static boolean validDimension(String name) {
        return !name.isEmpty() && Identifier.tryParse(name) != null;
    }

    private static void checkWorlds(MinecraftServer server, NbtCompound data) throws IOException {
        checkWorld(server, data.getString("Dimension"));
        if (data.contains("SpawnX") && data.contains("SpawnDimension")) checkWorld(server, data.getString("SpawnDimension"));
    }

    private static void checkWorld(MinecraftServer server, String name) throws IOException {
        Identifier id = Identifier.tryParse(name);
        if (id == null || server.getWorld(RegistryKey.of(RegistryKeys.WORLD, id)) == null)
            throw new IOException("Измерение игрока недоступно: " + name + ". Проверьте моды и датапаки мира.");
    }
}
