package dev.gitcraft.server;

import dev.gitcraft.core.Binding;
import dev.gitcraft.core.Disk;
import dev.gitcraft.core.PlayerSaves;
import dev.gitcraft.core.WorldGit;
import dev.gitcraft.core.Options;
import dev.gitcraft.core.WorldSession;
import dev.gitcraft.core.History;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.text.Text;
import static net.minecraft.server.command.CommandManager.literal;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.WorldSavePath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;
import java.util.concurrent.*;

public final class GitCraftServer implements DedicatedServerModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("GitCraft Server");
    public static final PlayerSaves PLAYERS = new PlayerSaves(LOG::info);
    private static volatile Session session;
    private static volatile boolean handedOff;

    public static void serverThreadStarted() { handedOff = true; }

    public static void mainReturned() {
        // Main also returns early for a bad datapack, incompatible world or failed session lock.
        if (!handedOff) finishAbortedStartup();
    }

    public static void finishAbortedStartup() {
        Session current = session;
        // An interrupted save of a live world must keep its journal for recovery on restart.
        if (current != null && current.heartbeat == null) {
            session = null;
            current.finish();
        }
    }

    @Override public void onInitializeServer() {
        try {
            LOG.info("Настройки GitCraft: {}", ServerConfig.template());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        CommandRegistrationCallback.EVENT.register((dispatcher,registry,environment) -> {
            var node=literal("gitcraft").requires(source -> source.hasPermissionLevel(3));
            for (String action : java.util.List.of("status","save","history","info","cache","cleanup"))
                node.then(literal(action).executes(ctx -> {
                    var current=session;
                    if (current==null || current.heartbeat==null) return 0;
                    var source=ctx.getSource();
                    if (action.equals("save")) {
                        if (!current.uploading) current.nextSave=0;
                        String result=current.uploading ? "Already saving" : "Save queued";
                        source.sendFeedback(()->Text.literal("GitCraft: "+result),false);
                    } else if (action.equals("status") || action.equals("info")) {
                        String value=action.equals("status") ? current.status+" | Last upload: "+History.time(current.lastSave)
                                +" | Last contact: "+TimeUnit.NANOSECONDS.toSeconds(System.nanoTime()-current.lastContact)+"s ago"
                                : current.world.getFileName()+" | "+current.config.name()+" | "+current.config.minutes()+" min | lease "+Options.lease+" min";
                        source.sendFeedback(()->Text.literal("GitCraft: "+value),false);
                    } else current.io.execute(()->{
                        try {
                            String result=current.query(action);
                            source.getServer().execute(()->source.sendFeedback(()->Text.literal("GitCraft: "+result),false));
                        } catch(Exception e) {
                            source.getServer().execute(()->source.sendError(Text.literal("GitCraft: "+e.getMessage())));
                        }
                    });
                    return 1;
                }));
            dispatcher.register(node);
        });
        ServerPlayConnectionEvents.JOIN.register((handler,sender,server)->{
            if (session!=null) session.stats.join(handler.player.getGameProfile().getName());
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler,server)->{
            if (session!=null) session.stats.leave(handler.player.getGameProfile().getName());
        });
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            if (session == null) throw new IllegalStateException("GitCraft: отсутствует блокировка мира");
            session.start(server);
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (session != null) session.tick(server);
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            Session current = session;
            session = null;
            if (current != null) current.finish();
        });
    }

    public static void prepare(Path saves, String name) throws IOException {
        Path root = saves.toRealPath();
        Path world = root.resolve(name).normalize();
        Path game = FabricLoader.getInstance().getGameDir().toRealPath();
        Path data = game.resolve("gitcraft/server");
        if (name.isBlank() || !root.equals(world.getParent()) || Files.isSymbolicLink(world)
                || game.startsWith(world) || data.startsWith(world) || world.startsWith(data)
                || FabricLoader.getInstance().getConfigDir().toRealPath().startsWith(world))
            throw new IOException("GitCraft: укажите отдельную папку мира в level-name");
        var config = ServerConfig.load(world, data);
        Path home = data.resolve(UUID.nameUUIDFromBytes(world.toString().getBytes(StandardCharsets.UTF_8)).toString());
        LOG.info("Проверяем мир {} перед запуском. Владелец сеанса — {}", world, config.name());
        Binding binding = new Binding(home, world, WorldSession::check);
        try {
            boolean claimed = binding.openServer(config.origin(), config.name(), (stage,percent)->{
                if (percent<0 || percent%10==0)
                    LOG.info("GitCraft {} {} · {}",stage.startsWith("Распаковываем") ? "unpack" : "download",percent<0?"...":percent+"%",stage);
            });
            session = new Session(config, home, world, binding, claimed);
            if (claimed) {
                var differences=WorldSession.differences(world);
                if (!differences.isEmpty()) LOG.warn("GitCraft mod differences: {}", differences);
            }
        } catch (IOException | RuntimeException e) {
            if (session!=null) { finishAbortedStartup(); } else binding.close();
            LOG.error("GitCraft startup failed: {}",e.getMessage());
            throw e;
        }
    }

    private static final class Session {
        final ServerConfig config;
        final Path home;
        final Path world;
        final Binding binding;
        final ScheduledExecutorService io = Executors.newSingleThreadScheduledExecutor(r -> {
            var thread = new Thread(r, "GitCraft server sync");
            thread.setDaemon(true);
            return thread;
        });
        final WorldSession stats=new WorldSession();
        volatile long lastSave;
        volatile String status="Ready";
        String query(String action) throws IOException {
            if (action.equals("history")) {
                var lines=History.list(config.origin(),1,null).entries().stream().limit(10).map(History.Version::label).toList();
                return lines.isEmpty() ? "No snapshots in last 100 commits" : String.join("\n",lines);
            }
            if (action.equals("cleanup")) binding.cleanup();
            return "Cache "+History.mib(binding.cacheSize())+" / "+Options.cacheMiB+" MiB";
        }
        boolean claimed;
        volatile boolean uploading;
        volatile boolean lost;
        volatile long lastContact = System.nanoTime();
        volatile long nextSave;
        ScheduledFuture<?> heartbeat;

        Session(ServerConfig config, Path home, Path world, Binding binding, boolean claimed) {
            this.config = config;
            this.home = home;
            this.world = world;
            this.binding = binding;
            this.claimed = claimed;
            binding.uploadProgress((stage,p)->status=stage+" "+p+"%");
        }

        void start(MinecraftServer server) {
            if (!server.getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize().equals(world))
                throw new IllegalStateException("GitCraft: путь к миру изменился");
            try {
                stats.start(server);
                if (claimed) {
                    binding.serverStarted();
                } else {
                    server.saveAll(true, true, true);
                    binding.publishGenerated(config.name());
                    claimed = true;
                }
                lastContact = System.nanoTime();
            } catch (IOException e) {
                throw new UncheckedIOException("GitCraft: не удалось подтвердить владение миром", e);
            }
            nextSave = System.nanoTime() + TimeUnit.MINUTES.toNanos(config.minutes());
            heartbeat = io.scheduleWithFixedDelay(() -> {
                try {
                    binding.renew();
                    lastContact = System.nanoTime();
                } catch (WorldGit.LeaseLost e) {
                    lost = true;
                } catch (Exception e) {
                    LOG.warn("Не удалось продлить блокировку мира", e);
                }
            }, Options.renewal(), Options.renewal(), TimeUnit.MINUTES);
            LOG.info("GitCraft ready / GitCraft готов. Отправка мира каждые {} мин.", config.minutes());
        }

        void tick(MinecraftServer server) {
            if (heartbeat == null || server.isStopping()) return;
            long now = System.nanoTime();
            if (lost) {
                LOG.error("Блокировка передана или снята вручную. Останавливаем сервер и сохраняем копию локально.");
                server.stop(false);
                return;
            }
            if (now - lastContact >= TimeUnit.MINUTES.toNanos(Options.lease-Options.renewal())) {
                LOG.error("GitCraft lease timeout. Stopping server to preserve local progress.");
                server.stop(false);
                return;
            }
            if (uploading || now < nextSave) return;
            nextSave = now + TimeUnit.MINUTES.toNanos(config.minutes());
            try {
                stats.flush();
                status="Saving";
                server.saveAll(true, true, true);
                Path copy = Files.createTempDirectory(home, "checkpoint-");
                try {
                    Disk.copyWorld(world, copy);
                } catch (IOException | RuntimeException e) {
                    Disk.delete(copy);
                    throw e;
                }
                uploading = true;
                io.execute(() -> upload(copy));
            } catch (Exception e) {
                status="Copy error"; LOG.error("GitCraft: snapshot failed",e);
            }
        }

        void upload(Path copy) {
            try {
                binding.checkpoint(copy);
                lastContact = System.nanoTime();
                lastSave=System.currentTimeMillis();
                status="Synced";
                LOG.info("GitCraft: snapshot uploaded / Промежуточное сохранение отправлено");
            } catch (WorldGit.LeaseLost e) {
                lost = true;
            } catch (Exception e) {
                status="Upload error, saved locally";
                if (Options.retry) nextSave=System.nanoTime()+TimeUnit.MINUTES.toNanos(1);
                LOG.error("GitCraft: upload failed, saved locally",e);
            } finally {
                uploading = false;
                try { Disk.delete(copy); }
                catch (IOException e) { LOG.warn("Не удалось удалить временную копию", e); }
            }
        }

        void finish() {
            stats.finish();
            if (heartbeat != null) heartbeat.cancel(false);
            // Queue behind any in-flight checkpoint, after vanilla has closed session.lock.
            var completed = io.submit(() -> {
                try (binding) {
                    if (claimed) {
                        binding.finishWithRetry();
                        if (heartbeat == null) LOG.info("Запуск прерван. Проверка блокировки завершена.");
                        else LOG.info("Final upload OK, world free / Итоговое сохранение отправлено. Мир свободен.");
                    }
                } catch (Binding.ArchivedConflict e) {
                    LOG.warn("{}", e.getMessage());
                } catch (Exception e) {
                    LOG.error("Ошибка завершения синхронизации. Проверьте локальное сохранение перед перезапуском", e);
                }
            });
            io.shutdown();
            try { completed.get(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            catch (ExecutionException e) { LOG.error("Ошибка остановки GitCraft", e); }
        }
    }
}
