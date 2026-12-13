package dev.gitcraft.client;

import com.mojang.authlib.GameProfile;
import dev.gitcraft.core.*;
import net.minecraft.block.Blocks;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.nbt.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.eclipse.jgit.api.Git;

import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.UUID;
import java.util.concurrent.*;

public final class PositionScenario implements ClientModInitializer {
    private static final String NAME = "CaveTester";
    private static final UUID ID = UUID.fromString("de3af006-f4a0-4771-902b-bdcc300e0401");
    private static final BlockPos BED = new BlockPos(-27, 74, 31);
    private final Path profile = Path.of(System.getProperty("gitcraft.test.profile")).toAbsolutePath().normalize();
    private final Path remote = profile.resolve("remote.git");
    private final Path offline = profile.resolve("offline.git");
    private final long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
    private CompletableFuture<Void> serverTask;
    private WorldGit observer;
    private long nextProbe;
    private int step;
    private boolean controlChecked;

    @Override public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (step < 0) return;
            try { tick(client); }
            catch (Throwable problem) {
                problem.printStackTrace();
                step = -1;
                client.scheduleStop();
            }
        });
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static void position(NbtCompound data, int y) {
        var pos = new NbtList();
        pos.add(NbtDouble.of(8.5)); pos.add(NbtDouble.of(y)); pos.add(NbtDouble.of(-3.5));
        data.put("Pos", pos);
    }

    private static void bed(NbtCompound data) {
        data.putInt("SpawnX", BED.getX()); data.putInt("SpawnY", BED.getY()); data.putInt("SpawnZ", BED.getZ());
        data.putString("SpawnDimension", "minecraft:overworld");
        data.putBoolean("SpawnForced", true);
    }

    private void seedWorld(Path seed, Path world, boolean survival) throws Exception {
        Disk.copyWorld(seed, world);
        var level = world.resolve("level.dat").toFile();
        var root = NbtIo.readCompressed(level);
        var host = root.getCompound("Data").getCompound("Player");
        require(!host.isEmpty(), "Use a seed world that has been played in singleplayer");
        host.putUuid("UUID", ID);
        host.remove("gitcraft:save_order"); // Existing 0.2.2 save
        host.putString("Dimension", "minecraft:overworld");
        host.putInt("playerGameType", survival ? 0 : 3);
        host.putBoolean("NoGravity", !survival);
        host.getCompound("abilities").putBoolean("flying", !survival);
        position(host, 95); bed(host); host.putInt("SpawnY",95);
        NbtIo.writeCompressed(root,level);
        var personal = host.copy();
        position(personal, 21); bed(personal);
        personal.putInt("DataVersion",root.getCompound("Data").getInt("DataVersion"));
        NbtIo.writeCompressed(personal,Files.createDirectories(world.resolve("playerdata")).resolve(ID+".dat").toFile());
    }

    private void open(MinecraftClient client,String name) throws Exception {
        try(var binding = new Binding(GitCraft.home(name), GitCraft.saves().resolve(name))) {
            binding.configure(remote.toString());
        }
        client.createIntegratedServerLoader().start(new TitleScreen(),name);
    }

    private void tick(MinecraftClient client) throws Exception {
        require(System.nanoTime() < deadline, "Timeout at step " + step);
        if (!controlChecked && step == 0 && client.currentScreen instanceof TitleScreen title && client.getOverlay() == null) {
            require(profile.equals(client.runDirectory.toPath().toAbsolutePath().normalize()), "Test requires an isolated profile");
            seedWorld(Path.of(System.getProperty("gitcraft.test.seed")).toAbsolutePath().normalize(),
                    GitCraft.saves().resolve("Control"),false);
            step = 10;
            client.createIntegratedServerLoader().start(title,"Control");
        } else if (step == 10 && client.player != null) {
            var server = client.getServer();
            serverTask = CompletableFuture.runAsync(() -> {
                assertPlayer(server.getPlayerManager().getPlayer(ID),World.OVERWORLD,95,new BlockPos(BED.getX(),95,BED.getZ()));
                prepareCave(server.getOverworld(),21);
            },server);
            step++;
        } else if (step == 11 && serverTask.isDone()) {
            serverTask.join();
            controlChecked = true;
            step = 0;
            client.world.disconnect(); client.disconnect(new TitleScreen());
        } else if (step == 0 && client.currentScreen instanceof TitleScreen && client.getOverlay() == null) {
            require(profile.equals(client.runDirectory.toPath().toAbsolutePath().normalize()), "Test requires an isolated profile");
            try (var git = Git.init().setBare(true).setDirectory(remote.toFile()).call()) {}
            seedWorld(GitCraft.saves().resolve("Control"),GitCraft.saves().resolve("First"),true);
            observer = new WorldGit(profile.resolve("observer"),remote.toString());
            step++; open(client,"First");
        } else if (step == 1 && client.player != null) {
            var server = client.getServer();
            serverTask = CompletableFuture.runAsync(() -> {
                var player = server.getPlayerManager().getPlayer(ID);
                require(player.interactionManager.getGameMode()==net.minecraft.world.GameMode.SURVIVAL,"expected survival mode");
                assertPlayer(player, World.OVERWORLD, 21, BED);
                try { statusChecks(); recoveryChecks(server, player); lanChecks(server, player); } catch(Exception e) { throw new CompletionException(e); }
                prepareCave(server.getWorld(World.NETHER),35);
                prepareCave(server.getWorld(World.NETHER),42);
                player.teleport(server.getWorld(World.NETHER),8.5,35,-3.5,0,0);
                player.setSpawnPoint(World.OVERWORLD,BED,0,true,false);
                try {
                    var active = GitCraft.class.getDeclaredField("active"); active.setAccessible(true);
                    var play = active.get(null);
                    var next = play.getClass().getDeclaredField("next"); next.setAccessible(true);
                    next.setLong(play,System.nanoTime());
                } catch (ReflectiveOperationException e) { throw new CompletionException(e); }
            },server);
            step++;
        } else if (step == 2 && serverTask.isDone() && System.nanoTime() >= nextProbe) {
            serverTask.join();
            nextProbe = System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
            require(observer.read().busy(), "lost lease during checkpoint");
            Path snapshot = Files.createTempDirectory(profile,"snapshot");
            try {
                observer.restore(snapshot);
                var data=NbtIo.readCompressed(snapshot.resolve("playerdata/"+ID+".dat").toFile());
                if (!data.getString("Dimension").equals("minecraft:the_nether")) return;
                require(Math.abs(data.getList("Pos",NbtElement.DOUBLE_TYPE).getDouble(1)-35)<0.6 && data.getInt("SpawnY")==BED.getY(),"checkpoint position/bed");
                var embedded = NbtIo.readCompressed(snapshot.resolve("level.dat").toFile()).getCompound("Data").getCompound("Player");
                require(embedded.getLong(PlayerSaves.SAVE_ORDER)>0 && data.getLong(PlayerSaves.SAVE_ORDER)>embedded.getLong(PlayerSaves.SAVE_ORDER),
                        "snapshot must retain the order of the two independent player writes");
            } finally { Disk.delete(snapshot); }
            Files.move(remote,offline);
            var server=client.getServer();
            serverTask=CompletableFuture.runAsync(()->{
                var player=server.getPlayerManager().getPlayer(ID);
                player.teleport(server.getWorld(World.NETHER),8.5,42,-3.5,0,0);
                player.setSpawnPoint(World.OVERWORLD,null,0,false,false);
            },server);
            step++;
        } else if (step == 3 && serverTask.isDone()) {
            serverTask.join(); step++; client.world.disconnect(); client.disconnect(new TitleScreen());
        } else if (step == 4 && client.getServer()==null) {
            Binding first;
            try { first=new Binding(GitCraft.home("First"),GitCraft.saves().resolve("First")); }
            catch(java.io.IOException busy) { return; }
            try (first) {
                require(first.pending(),"lost offline save");
                Files.move(offline,remote); first.recover();
            }
            step++; open(client,"Second");
        } else if (step == 5 && client.player!=null) {
            var server=client.getServer();
            serverTask=CompletableFuture.runAsync(()->{
                assertPlayer(server.getPlayerManager().getPlayer(ID),World.NETHER,42,null);
                var pm = server.getPlayerManager();
                var guest = pm.createPlayer(new GameProfile(LAN_ID, "LanGuest"));
                pm.loadPlayerData(guest);
                require(guest.getInventory().getStack(0).getCount() == 13, "guest inventory lost on second device");
                require(server.getPermissionLevel(server.getHostProfile()) == 0, "host privileges survived restart");
            },server);
            step++;
        } else if (step == 6 && serverTask.isDone()) {
            serverTask.join(); step++; client.world.disconnect(); client.disconnect(new TitleScreen());
        } else if (step == 7 && !Files.exists(GitCraft.home("Second").resolve("pending.properties"))) {
            Files.writeString(profile.resolve("PASSED"),"Cave, bed, checkpoint, dimension, offline exit and second device passed");
            step=-1; client.scheduleStop();
        }
    }

    private static void prepareCave(net.minecraft.server.world.ServerWorld world,int y) {
        for (int x=6;x<=10;x++) for (int z=-6;z<=-2;z++) for (int h=y-1;h<=y+3;h++) {
            boolean wall=x==6 || x==10 || z==-6 || z==-2 || h==y-1 || h==y+3;
            world.setBlockState(new BlockPos(x,h,z),(wall?Blocks.STONE:Blocks.AIR).getDefaultState(),2);
        }
    }

    private static void assertPlayer(ServerPlayerEntity p,net.minecraft.registry.RegistryKey<World> dim,int y,BlockPos spawn) {
        require(p!=null && p.getWorld().getRegistryKey().equals(dim),"wrong player or dimension");
        require(Math.abs(p.getX()-8.5)<0.2 && Math.abs(p.getY()-y)<0.6 && Math.abs(p.getZ()+3.5)<0.2,
                "position "+p.getPos()+" expected cave Y="+y);
        require(java.util.Objects.equals(p.getSpawnPointPosition(),spawn),"personal respawn point");
        if (spawn!=null) require(p.getSpawnPointDimension().equals(World.OVERWORLD),"respawn dimension");
    }

    private static final UUID LAN_ID = UUID.fromString("63166409-3470-4bfc-b76b-92c514e9d245");

    private static void statusChecks() throws Exception {
        var api = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var state = new java.util.concurrent.atomic.AtomicReference<>("format=1\nowner=abc\nnick=Alex\nfinished=last\n");
        var rev = new java.util.concurrent.atomic.AtomicInteger(1);
        api.createContext("/contents/state", exchange -> {
            int status = 200;
            var reply = new com.google.gson.JsonObject();
            if (exchange.getRequestMethod().equals("GET")) {
                require("ref=gitcraft-world-v1".equals(exchange.getRequestURI().getQuery()), "wrong branch");
                reply.addProperty("sha", String.valueOf(rev.get()));
                reply.addProperty("content", java.util.Base64.getEncoder().encodeToString(state.get().getBytes()));
            } else {
                var body = com.google.gson.JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes())).getAsJsonObject();
                require("gitcraft-world-v1".equals(body.get("branch").getAsString()), "wrong release branch");
                if (!String.valueOf(rev.get()).equals(body.get("sha").getAsString())) status = 409;
                else {
                    state.set(new String(java.util.Base64.getDecoder().decode(body.get("content").getAsString())));
                    rev.incrementAndGet();
                }
            }
            byte[] bytes = reply.toString().getBytes();
            exchange.sendResponseHeaders(status, bytes.length);
            try (var out = exchange.getResponseBody()) { out.write(bytes); }
        });
        api.start();
        try {
            String endpoint = "http://127.0.0.1:" + api.getAddress().getPort() + "/contents/state";
            var previous = GithubAccount.readState(endpoint, "test");
            require(previous.nick().equals("Alex") && !previous.expired(), "legacy status");
            rev.incrementAndGet();
            try { GithubAccount.writeRelease(endpoint, "test", previous); throw new AssertionError("stale release"); }
            catch (java.io.IOException expected) { require(state.get().contains("owner=abc"), "stale release changed owner"); }
            GithubAccount.writeRelease(endpoint, "test", GithubAccount.readState(endpoint, "test"));
            var free = GithubAccount.readState(endpoint, "test");
            require(!free.busy() && free.finished().equals("last"), "manual release");
        } finally { api.stop(0); }
    }

    private static void lanChecks(MinecraftServer server, ServerPlayerEntity host) throws Exception {
        var address = new InetSocketAddress("127.0.0.1", 22567);
        var pm = server.getPlayerManager();
        var online = new GameProfile(LAN_ID, "LanGuest");
        var offline = new GameProfile(net.minecraft.util.Uuids.getOfflinePlayerUuid("LanGuest"), "LanGuest");
        var connection = new net.minecraft.network.ClientConnection(net.minecraft.network.NetworkSide.SERVERBOUND) {
            @Override public java.net.SocketAddress getAddress() { return address; }
            @Override public void send(net.minecraft.network.packet.Packet<?> packet) {}
            @Override public void send(net.minecraft.network.packet.Packet<?> packet, net.minecraft.network.PacketCallbacks callbacks) {}
        };
        var original = pm.createPlayer(offline);
        original.getInventory().setStack(0, new net.minecraft.item.ItemStack(net.minecraft.item.Items.DIAMOND, 9));
        Path dir = server.getSavePath(net.minecraft.util.WorldSavePath.PLAYERDATA);
        var data = original.writeNbt(new NbtCompound());
        data.putInt("DataVersion", net.minecraft.SharedConstants.getGameVersion().getSaveVersion().getId());
        NbtIo.writeCompressed(data, dir.resolve(offline.getId() + ".dat").toFile());
        require(pm.checkCanJoin(address, online)==null, "automatic migration denied");
        require(Files.exists(dir.resolve(LAN_ID + ".dat")), "guest inventory not copied");
        var dispatcher = server.getCommandManager().getDispatcher();
        require(pm.checkCanJoin(address, offline)==null, "shared offline progress denied");
        require(pm.checkCanJoin(address, online) == null, "verified guest could not return");
        var guest = pm.createPlayer(online);
        pm.onPlayerConnect(connection, guest);
        require(guest.getInventory().getStack(0).getCount() == 9, "legacy inventory lost");
        require(server.getPermissionLevel(online) == 0 && !pm.isOperator(online), "unexpected guest privileges");
        require(!dispatcher.getRoot().getChild("give").canUse(guest.getCommandSource()), "guest can use give");
        guest.getInventory().getStack(0).increment(4);
        guest.networkHandler.onDisconnected(net.minecraft.text.Text.literal("test end"));
        require(server.getPermissionLevel(online) == 0, "privileges survived logout");
        require(server.getPermissionLevel(host.getGameProfile()) == 0 && !pm.isOperator(host.getGameProfile()),
                "unexpected host privileges");
    }

    private static void recoveryChecks(MinecraftServer server,ServerPlayerEntity player) throws Exception {
        Path dir=server.getSavePath(net.minecraft.util.WorldSavePath.PLAYERDATA);
        UUID id=UUID.randomUUID();
        var guest=new GameProfile(id,"PreviousGuest");
        var address=new InetSocketAddress("127.0.0.1",12345);
        var pm=server.getPlayerManager();
        require(pm.checkCanJoin(address,guest)==null,"new guest denied");
        var data=player.writeNbt(new NbtCompound());
        data.putInt("DataVersion",net.minecraft.SharedConstants.getGameVersion().getSaveVersion().getId());
        data.putUuid("UUID",id);
        Path file=dir.resolve(id+".dat"), old=dir.resolve(id+".dat_old");
        Files.writeString(file,"broken");
        require(pm.checkCanJoin(address,guest)!=null,"corruption silently became a new player");
        NbtIo.writeCompressed(data,old.toFile());
        require(pm.checkCanJoin(address,guest)==null,"backup recovery denied");
        var restored=NbtIo.readCompressed(file.toFile());
        require(restored.getList("Pos",NbtElement.DOUBLE_TYPE).equals(data.getList("Pos",NbtElement.DOUBLE_TYPE)),"old file position");
        Files.delete(old);
        data.putString("Dimension","example:missing"); NbtIo.writeCompressed(data,file.toFile());
        require(pm.checkCanJoin(address,guest)!=null,"unavailable dimension admitted");
        data.putString("Dimension","minecraft:overworld"); data.putUuid("UUID",UUID.randomUUID());
        NbtIo.writeCompressed(data,file.toFile());
        require(pm.checkCanJoin(address,guest)!=null,"foreign UUID admitted");
        data.putUuid("UUID",id); data.remove("Pos"); NbtIo.writeCompressed(data,file.toFile());
        require(pm.checkCanJoin(address,guest)!=null,"incomplete position admitted");
        Files.delete(file);
        // Simulate older personal data and a newer host-only write after an interrupted save.
        var host=server.getSaveProperties().getPlayerData();
        var original=host.copy();
        try {
            host.putUuid("UUID",id);
            position(host,44);
            host.putLong(PlayerSaves.SAVE_ORDER,200);
            data=host.copy();
            data.putInt("DataVersion",net.minecraft.SharedConstants.getGameVersion().getSaveVersion().getId());
            data.putLong(PlayerSaves.SAVE_ORDER,199);
            position(data,18);
            NbtIo.writeCompressed(data,file.toFile());
            require(pm.checkCanJoin(address,guest)==null,"newer embedded record denied");
            require(NbtIo.readCompressed(file.toFile()).getList("Pos",NbtElement.DOUBLE_TYPE).getDouble(1)==44,"lost latest embedded write");
            Files.delete(file);
            data.putLong(PlayerSaves.SAVE_ORDER,201);
            NbtIo.writeCompressed(data,old.toFile());
            require(pm.checkCanJoin(address,guest)==null,"backup with newer sequence denied");
            require(NbtIo.readCompressed(file.toFile()).getList("Pos",NbtElement.DOUBLE_TYPE).getDouble(1)==18,"restored stale embedded record over newer backup");
            Files.delete(file); Files.delete(old);
            require(pm.checkCanJoin(address,new GameProfile(UUID.randomUUID(),"AnotherGuest"))==null,"new player in imported world denied");
            require(NbtIo.readCompressed(file.toFile()).getUuid("UUID").equals(id),"previous host lost their only copy");
        } finally {
            for (String key : java.util.List.copyOf(host.getKeys())) host.remove(key);
            host.copyFrom(original);
        }
        Path oldLevel=dir.getParent().resolve("level.dat_old");
        byte[] previousLevel=Files.exists(oldLevel)?Files.readAllBytes(oldLevel):null;
        try {
            Files.delete(file);
            var levelData=new NbtCompound();
            levelData.put("Player",data);
            levelData.putInt("DataVersion",data.getInt("DataVersion"));
            var root=new NbtCompound();
            root.put("Data",levelData);
            NbtIo.writeCompressed(root,oldLevel.toFile());
            require(pm.checkCanJoin(address,guest)==null && Files.exists(file),"host in level.dat_old lost");
            require(NbtIo.readCompressed(file.toFile()).getLong(PlayerSaves.SAVE_ORDER)==201,"wrong backup restored");
            Files.delete(file);
            data.putString("Dimension","test:temporarily_missing");
            NbtIo.writeCompressed(root,oldLevel.toFile());
            require(pm.checkCanJoin(address,guest)!=null && Files.exists(file),"last backup must survive unavailable dimension");
            require(NbtIo.readCompressed(file.toFile()).getString("Dimension").equals("test:temporarily_missing"),"rewrote dimension");
        } finally {
            if (previousLevel==null) Files.deleteIfExists(oldLevel); else Files.write(oldLevel,previousLevel);
        }
    }
}
