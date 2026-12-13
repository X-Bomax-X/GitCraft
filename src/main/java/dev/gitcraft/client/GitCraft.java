package dev.gitcraft.client;

import dev.gitcraft.core.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import static dev.gitcraft.client.Ui.t;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.screen.v1.*;
import net.fabricmc.fabric.api.event.lifecycle.v1.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.*;
import net.minecraft.client.gui.screen.world.SelectWorldScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.text.TranslatableTextContent;
import net.minecraft.client.toast.SystemToast;
import net.minecraft.server.MinecraftServer;
import net.minecraft.text.Text;
import net.minecraft.util.WorldSavePath;
import org.slf4j.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

public final class GitCraft implements ClientModInitializer {
    static final Logger LOG = LoggerFactory.getLogger("GitCraft");
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "GitCraft Git"); t.setDaemon(true); return t;
    });
    private static long interval() { return TimeUnit.MINUTES.toNanos(Options.minutes); }
    private static long nextRepair;
    private static volatile boolean repairQueued;
    private static boolean cacheChecked;
    private static volatile boolean opening;
    private static String permit;
    private static volatile Play active;

    private static final class Play {
        final String folder;
        final Binding binding;
        // A respawn can replace the player entity within this session.
        final PlayerSaves players = new PlayerSaves(GitCraft::report);
        volatile MinecraftServer server;
        final WorldSession stats=new WorldSession();
        volatile long next = System.nanoTime() + interval();
        volatile String status=t("Загрузка","Loading");
        volatile long lastSave;
        volatile int color=0x8dd4ff;
        volatile boolean lost;
        void state(String label,int rgb){status=label;color=rgb;}
        volatile boolean uploading;
        long nextRenew = System.nanoTime() + TimeUnit.MINUTES.toNanos(Options.renewal());
        volatile boolean renewing;
        Play(String folder, Binding binding) { this.folder = folder; this.binding = binding; }
    }

    public static boolean manages(MinecraftServer server) {
        Play play = active;
        return server != null && play != null && play.server == server;
    }

    public static PlayerSaves players(MinecraftServer server) {
        Play play = active;
        return server != null && play != null && play.server == server ? play.players : null;
    }

    static MinecraftClient mc() { return MinecraftClient.getInstance(); }
    static Text txt(String s) { return Text.literal(s); }
    static Path saves() { return mc().getLevelStorage().getSavesDirectory().toAbsolutePath().normalize(); }
    static Path root() { return saves().getParent().resolve("gitcraft/worlds"); }
    static Path home(String folder) {
        UUID id = UUID.nameUUIDFromBytes(folder.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
        return root().resolve(id.toString());
    }
    static void validateFolder(String name) throws IOException {
        if (name.isBlank() || !name.equals(name.strip()) || name.endsWith(".") || name.startsWith(".")
                || name.matches(".*[\\\\/:<>\"|?*\\p{Cntrl}].*") || name.matches("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?")
                || Files.isSymbolicLink(saves().resolve(name))) throw new IOException(t("Недопустимое имя папки мира","Invalid folder name"));
    }
    static String origin(String slug) throws IOException {
        if (!slug.matches("[A-Za-z0-9-]+/[A-Za-z0-9_.-]+") || slug.endsWith("/.") || slug.endsWith("/.."))
            throw new IOException(t("Укажите репозиторий в формате владелец/репозиторий","Enter owner/repository"));
        return "https://github.com/" + slug + ".git";
    }

    @Override public void onInitializeClient() {
        try { Options.load(net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("gitcraft.properties")); }
        catch (IOException e) { LOG.warn("GitCraft config",e); }
        HudRenderCallback.EVENT.register((context,delta)->{
            Play p=active;
            if (p==null || p.server==null || !Options.hud || mc().options.hudHidden || mc().player==null) return;
            String value="GitCraft  ·  "+p.status+(p.lastSave==0?"":"  "+History.time(p.lastSave).substring(9));
            int left=mc().getWindow().getScaledWidth()-mc().textRenderer.getWidth(value)-10;
            context.fill(left-4,5,mc().getWindow().getScaledWidth()-5,20,0xbd111c26);
            context.drawTextWithShadow(mc().textRenderer,value,left,9,p.color);
        });
        ServerPlayConnectionEvents.JOIN.register((handler,sender,server)->{
            if (manages(server)) active.stats.join(handler.player.getGameProfile().getName());
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler,server)->{
            if (manages(server)) active.stats.leave(handler.player.getGameProfile().getName());
        });
        WorldGit.login = GithubAccount::token;
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            Ui.language();
            if (screen instanceof GameMenuScreen && manages(client.getServer())) {
                Play p=active;
                Screens.getButtons(screen).add(ButtonWidget.builder(txt(t("Синхронизация","Sync now")),b->{
                    if (p.uploading || p.lost) return;
                    p.server.execute(()->{p.next=0;tickServer(p.server);});
                }).dimensions(4,4,103,20).build());
            }
            if (manages(client.getServer()) && screen.getClass().getName().equals("link.e4steam.lan.LanSettingsScreen")) {
                for (var button : Screens.getButtons(screen)) {
                    if (button.getMessage().getContent() instanceof TranslatableTextContent label
                            && label.getKey().equals("text.e4steam_minecraft.lan.cheats")) {
                        button.active = false;
                        button.setTooltip(Tooltip.of(txt(t("GitCraft отключает читы в мирах, связанных с репозиторием","Cheats are disabled in GitCraft worlds"))));
                    }
                }
            }
            if (screen instanceof SelectWorldScreen || screen instanceof TitleScreen)
                Screens.getButtons(screen).add(ButtonWidget.builder(txt("GitCraft"),
                        b -> client.setScreen(new Hub(screen))).dimensions(4, 3, 60, 16).build());
        });
        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            Play play = active;
            if (play != null && play.folder.equals(server.getSavePath(WorldSavePath.ROOT).normalize().getFileName().toString()))
                play.server = server;
        });
        ServerLifecycleEvents.SERVER_STARTED.register(server->{
            if (manages(server)) {
                try { active.stats.start(server); }
                catch(IOException e){ LOG.warn("GitCraft stats",e); }
                active.state(t("Мир загружен","Loaded"),0x61e6ae);
            }
        });
        ServerTickEvents.END_SERVER_TICK.register(GitCraft::tickServer);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            Play play = active;
            if (play != null && play.server == server) finish(play);
        });
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (!cacheChecked) {
                cacheChecked = true;
                Path worlds = root();
                IO.execute(() -> CacheStorage.maintainClient(worlds));
            }
            Play play = active;
            if (play!=null && play.lost && play.server!=null && !play.server.isStopping()) {
                play.server.stop(false);
                return;
            }
            if (play != null && !play.renewing && System.nanoTime() >= play.nextRenew) {
                play.nextRenew = System.nanoTime() + TimeUnit.MINUTES.toNanos(Options.renewal());
                play.renewing = true;
                IO.execute(() -> {
                    try { if (active == play) play.binding.renew(); }
                    catch (WorldGit.LeaseLost e) { play.lost=true;report(e.getMessage()); }
                    catch (IOException e) { play.state(t("Нет связи","Offline"),0xffbb55);report(e.getMessage()); }
                    finally { play.renewing = false; }
                });
            }
            if (play != null && play.server == null && (client.currentScreen instanceof SelectWorldScreen
                    || client.currentScreen instanceof TitleScreen || client.currentScreen instanceof Hub || client.currentScreen instanceof SetupScreen))
                finish(play);
            if (System.nanoTime() - nextRepair >= 0 && !repairQueued) {
                nextRepair = System.nanoTime() + TimeUnit.MINUTES.toNanos(1);
                repairQueued = true;
                IO.execute(() -> { try { repair(); } finally { repairQueued = false; } });
            }
        });
    }

    static void report(String message) {
        LOG.info("{}", message);
        if (!Options.notifications) return;
        MinecraftClient client = mc();
        client.execute(() -> {
            String shortText = message.lines().findFirst().orElse(message);
            if (client.player != null) client.player.sendMessage(txt("[GitCraft] " + shortText), false);
            else SystemToast.show(client.getToastManager(), SystemToast.Type.WORLD_BACKUP, txt("GitCraft"), txt(shortText));
        });
    }

    static void error(Screen back, Exception e) {
        LOG.warn("GitCraft", e);
        mc().setScreen(new NoticeScreen(() -> mc().setScreen(back), txt("GitCraft"),
                txt(Objects.toString(e.getMessage(), e.getClass().getSimpleName()).lines().limit(3)
                        .collect(java.util.stream.Collectors.joining(" ")))));
    }

    static void busy(String message) {
        mc().setScreen(new BusyScreen(message));
    }

    static <T> void task(Screen back, String message, Callable<T> work, Consumer<T> done) {
        task(back, message, work, done, IO);
    }

    static <T> void task(Screen back, String message, Callable<T> work, Consumer<T> done, Executor executor) {
        busy(message);
        executor.execute(() -> {
            try {
                T result = work.call();
                mc().execute(() -> done.accept(result));
            } catch (Exception e) { mc().execute(() -> error(back, e)); }
        });
    }

    public static boolean intercept(Screen parent, String folder) {
        if (folder.equals(permit)) { permit = null; return false; }
        if (!Files.exists(home(folder).resolve("binding.properties"))) return false;
        open(parent, folder, null);
        return true;
    }

    static void open(Screen back, String folder, String remote) {
        if (opening || active != null) { error(back, new IOException(t("GitCraft уже открывает мир","Already opening a world"))); return; }
        opening = true;
        String nick = mc().getSession().getUsername();
        BusyScreen download = new BusyScreen(t("Проверяем владельца и сохранение мира…","Checking world and owner…"));
        mc().setScreen(download);
        IO.execute(() -> {
            Binding binding = null;
            boolean transferred = false;
            boolean newBinding = false;
            try {
                validateFolder(folder);
                Path world=saves().resolve(folder);
                binding = new Binding(home(folder), world, WorldSession::check);
                newBinding = !Files.exists(home(folder).resolve("binding.properties"));
                if (remote != null) binding.configure(remote);
                binding.openClient(nick, download::progress);
                Play play = new Play(folder, binding);
                List<String> differences;
                try { differences=WorldSession.differences(world); }
                catch (Exception invalid) { binding.recover(); throw invalid; }
                binding.uploadProgress((stage,p)->play.state((switch(stage) {
                    case "Upload" -> t("Отправка","Upload");
                    case "Packing" -> t("Упаковка","Packing");
                    case "Index" -> t("Подготовка","Indexing");
                    default -> t("Готово","Done");
                })+" "+p+"%",0x8dd4ff));
                transferred = true;
                mc().execute(() -> {
                    opening = false;
                    active = play;
                    if (differences.isEmpty()) launch(back,play);
                    else mc().setScreen(new Ui.ModWarning(differences,()->launch(back,play),()->{
                        busy(t("Освобождаем мир…","Releasing world…"));
                        finish(play);
                        IO.execute(()->mc().execute(()->mc().setScreen(back)));
                    }));
                });
            } catch (Exception e) {
                mc().execute(() -> { opening = false; error(back, e); });
            } finally {
                if (!transferred && binding != null) {
                    try {
                        if (newBinding && !binding.pending()) Files.deleteIfExists(home(folder).resolve("binding.properties"));
                    } catch (IOException e) { LOG.warn("binding", e); }
                    close(binding);
                }
            }
        });
    }

    private static void launch(Screen back, Play play) {
        busy(t("Проверка блокировки…","Checking lease…"));
        IO.execute(()->{
            try {
                play.binding.clientReady();
                mc().execute(()->{
                    if (active!=play) return;
                    permit=play.folder;
                    try { mc().createIntegratedServerLoader().start(back, play.folder); }
                    catch(RuntimeException e) { finish(play); error(back,e); }
                    finally { permit=null; }
                });
            } catch(Exception e) { mc().execute(()->{finish(play);error(back,e);}); }
        });
    }

    private static void tickServer(MinecraftServer server) {
        Play play = active;
        if (play == null || play.server != server || play.uploading || System.nanoTime() - play.next < 0) return;
        play.next = System.nanoTime() + interval();
        Path frozen = null;
        try {
            play.state(t("Сохранение","Saving"),0x8dd4ff);
            play.stats.flush();
            server.saveAll(true, true, true);
            frozen = Files.createTempDirectory(home(play.folder), "checkpoint-");
            Disk.copyWorld(server.getSavePath(WorldSavePath.ROOT).normalize(), frozen);
            Path copy = frozen;
            play.uploading = true;
            IO.execute(() -> {
                try {
                    play.binding.checkpoint(copy);
                    play.lastSave=System.currentTimeMillis();
                    play.state(t("Сохранено","Synced"),0x61e6ae);
                    LOG.info("Отправлено сохранение {}", play.folder);
                } catch (WorldGit.LeaseLost e) { play.lost=true;report(e.getMessage()); }
                catch (Exception e) {
                    if (Options.retry) play.next=System.nanoTime()+TimeUnit.MINUTES.toNanos(1);
                    if (e instanceof org.eclipse.jgit.errors.TransportException || e.getCause() instanceof org.eclipse.jgit.api.errors.TransportException)
                        play.state(t("Нет связи","Offline"),0xffbb55);
                    else play.state(t("Ошибка отправки","Upload failed"),0xff8071);
                    report(t("Сохранено локально. ","Saved locally. ")+e.getMessage());
                }
                finally {
                    try { Disk.delete(copy); } catch (IOException e) { LOG.warn("checkpoint", e); }
                    play.uploading = false;
                }
            });
        } catch (Exception e) {
            if (frozen != null) try { Disk.delete(frozen); } catch (IOException ignored) { }
            play.state(t("Ошибка копии","Copy failed"),0xff8071);
            report(e.getMessage());
        }
    }

    private static synchronized void finish(Play play) {
        if (active != play) return;
        active = null;
        play.stats.finish();
        IO.execute(() -> {
            try { play.binding.finishWithRetry(); report(t("Мир свободен","World released")); }
            catch (Exception e) { report(t("Ожидает синхронизации: ","Sync pending: ") + e.getMessage()); }
            finally { close(play.binding); }
        });
    }

    private static void close(Binding binding) {
        try { binding.close(); } catch (IOException e) { LOG.warn("device lock", e); }
        CacheStorage.maintainClient(root());
    }

    private static void repair() {
        if (!Files.isDirectory(root())) return;
        try (var dirs = Files.list(root())) {
            for (Path dir : dirs.toList()) {
                if (!Files.isRegularFile(dir.resolve("pending.properties"))) continue;
                try {
                    String folder = Disk.read(dir.resolve("binding.properties")).getProperty("folder");
                    validateFolder(folder);
                    if (!home(folder).equals(dir) || (active != null && folder.equals(active.folder))) continue;
                    try (Binding binding = new Binding(dir, saves().resolve(folder))) { binding.recover(); }
                    report(t("Сохранение синхронизировано: ","Synced: ") + folder);
                } catch (Exception e) { LOG.warn("Ожидает синхронизации: {}", e.getMessage()); }
            }
        } catch (IOException e) { LOG.warn("Не удалось проверить сохранения", e); }
    }

    /** Vanilla closes the integrated server before MinecraftClient.close and then calls System.exit. */
    public static void drain() {
        Play play = active;
        if (play != null && play.server == null) finish(play);
        try { IO.submit(() -> {}).get(45, TimeUnit.SECONDS); }
        catch (Exception e) { LOG.warn("Оставшееся сохранение будет отправлено при запуске", e); }
    }
}

