package dev.gitcraft.core;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.WorldSavePath;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

public final class WorldSession {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("GitCraft");
    private final Map<String,Long> active = new HashMap<>();
    private final Properties stats = new Properties();
    private Path root;
    private long started;

    private static void validate(Path level) throws IOException {
        if (!Files.isRegularFile(level, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing level.dat");
        NbtCompound data;
        try { data = NbtIo.readCompressed(level.toFile()).getCompound("Data"); }
        catch (RuntimeException e) { throw new IOException("Corrupt level.dat",e); }
        if (!data.contains("LevelName",NbtElement.STRING_TYPE) || !data.contains("version",NbtElement.NUMBER_TYPE))
            throw new IOException("Incomplete level.dat");
        if (data.getInt("version")!=19133 || Math.max(data.getInt("DataVersion"),data.getCompound("Version").getInt("Id"))
                > SharedConstants.getGameVersion().getSaveVersion().getId()) throw new UnsupportedVersion();
    }
    private static final class UnsupportedVersion extends IOException {
        UnsupportedVersion() { super("Incompatible world / Несовместимая версия мира"); }
    }
    public static void check(Path dir) throws IOException {
        Path level=dir.resolve("level.dat");
        try { validate(level); }
        catch (UnsupportedVersion incompatible) { throw incompatible; }
        catch (IOException damaged) {
            Path old=dir.resolve("level.dat_old");
            try { validate(old); }
            catch (IOException invalid) { throw new IOException("GitCraft: повреждён или несовместим "+level,damaged); }
            if (Files.isSymbolicLink(level)) throw damaged;
            if (Files.exists(level)) Files.copy(level,dir.resolve("damaged-"+UUID.randomUUID()+".dat"));
            Path tmp=Files.createTempFile(dir,"restore-",".tmp");
            try {
                Files.copy(old,tmp,StandardCopyOption.REPLACE_EXISTING);
                Files.move(tmp,level,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(tmp); }
            LOG.warn("Restored level.dat from level.dat_old in {}",dir);
        }
    }

    private static Properties mods() {
        var result=new Properties();
        for (var mod:FabricLoader.getInstance().getAllMods()) {
            String id=mod.getMetadata().getId();
            if (mod.getContainingMod().isPresent() || mod.getMetadata().getEnvironment()!=net.fabricmc.loader.api.metadata.ModEnvironment.UNIVERSAL || Set.of("gitcraft","java","fabricloader","minecraft").contains(id)) continue;
            result.setProperty(id,mod.getMetadata().getVersion().getFriendlyString());
        }
        return result;
    }
    public static List<String> differences(Path world) throws IOException {
        Path file=world.resolve("gitcraft/mods.properties");
        if (!Options.checkMods || !Files.isRegularFile(file)) return List.of();
        var last=Disk.read(file);
        var now=mods();
        List<String> lines=new ArrayList<>();
        for (String id:new TreeSet<>(last.stringPropertyNames())) {
            if (!now.containsKey(id)) lines.add("− "+id+" "+last.getProperty(id));
            else if (!now.getProperty(id).equals(last.getProperty(id)))
                lines.add(id+" "+last.getProperty(id)+" → "+now.getProperty(id));
        }
        for (String id:new TreeSet<>(now.stringPropertyNames())) if (!last.containsKey(id)) lines.add("+ "+id);
        return lines;
    }
    public void start(MinecraftServer server) throws IOException {
        root=server.getSavePath(WorldSavePath.ROOT).resolve("gitcraft");
        if (Files.isSymbolicLink(root)) throw new IOException("Invalid world metadata directory");
        Files.createDirectories(root);
        Path file=root.resolve("players.properties");
        if (Files.exists(file)) stats.putAll(Disk.read(file));
        Disk.write(root.resolve("mods.properties"),mods());
        started=System.nanoTime();
    }
    private void add(String key,long value) {
        long prior=0;
        try { prior=Long.parseLong(stats.getProperty(key,"0")); } catch (NumberFormatException ignored) {}
        stats.setProperty(key,Long.toString(prior+value));
    }
    public void join(String name) {
        if (root!=null && active.putIfAbsent(name,System.nanoTime())==null) add("sessions."+name,1);
    }
    public void leave(String name) {
        Long then=active.remove(name);
        if (then!=null) add("ms."+name,(System.nanoTime()-then)/1000000);
    }
    public void flush() throws IOException {
        if (root==null || started==0) return;
        long now=System.nanoTime();
        active.replaceAll((name,then)->{ add("ms."+name,(now-then)/1000000); return now; });
        Disk.write(root.resolve("players.properties"),stats);
    }
    public void finish() {
        try { flush(); } catch (IOException e) { LOG.warn("Player statistics",e); }
        started=0;
    }
}
