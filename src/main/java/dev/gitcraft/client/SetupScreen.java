package dev.gitcraft.client;

import dev.gitcraft.core.*;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.*;
import net.minecraft.client.gui.widget.*;
import net.minecraft.text.Text;
import java.io.*;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;

final class SetupScreen extends Screen {
    private final Screen parent;
    private TextFieldWidget folder, repo;
    private String folderValue = "", repoValue = "";
    record Saved(String folder, String slug) {}


    SetupScreen(Screen parent) {
        super(Text.literal("GitCraft"));
        this.parent = parent;
    }

    static List<Saved> listSaved() {
        var saved=new ArrayList<Saved>();
        if (!Files.isDirectory(GitCraft.root())) return saved;
        try (var dirs = Files.list(GitCraft.root())) {
            for (Path dir : dirs.toList()) {
                Path config = dir.resolve("binding.properties");
                if (!Files.isRegularFile(config)) continue;
                try {
                    var binding = Disk.read(config);
                    String name = binding.getProperty("folder", "");
                    String url = binding.getProperty("origin", "");
                    GitCraft.validateFolder(name);
                    if (!GitCraft.home(name).equals(dir) || !url.startsWith("https://github.com/") || !url.endsWith(".git")) continue;
                    String slug = url.substring("https://github.com/".length(), url.length() - 4);
                    if (url.equals(GitCraft.origin(slug))) saved.add(new Saved(name, slug));
                } catch (IOException | IllegalArgumentException e) { GitCraft.LOG.warn(Ui.t("Ошибка чтения привязки {}","Error reading binding {}"), dir, e); }
            }
        } catch (IOException e) { GitCraft.LOG.warn(Ui.t("Ошибка чтения списка миров","Cannot list worlds"), e); }
        saved.sort(java.util.Comparator.comparing(Saved::folder, String.CASE_INSENSITIVE_ORDER));
        return saved;
    }

    @Override protected void init() {
        int x = width / 2 - 115, y = Math.max(21, height / 2 - 70);
        folder = field(x, y + 11, Ui.t("Папка мира","World folder"), folderValue);
        repo = field(x, y + 52, "GitHub", repoValue);
        addDrawableChild(ButtonWidget.builder(Text.literal(Ui.t("Выбор","Select")), b -> {
            try (var dirs = Files.list(GitCraft.saves())) {
                var names = dirs.filter(p -> Files.isRegularFile(p.resolve("level.dat")))
                        .map(p -> p.getFileName().toString()).sorted().toList();
                client.setScreen(new ChoiceScreen(this,Ui.t("Миры на этом устройстве","Local worlds"),names,s -> folderValue=s));
            } catch (IOException e) { GitCraft.error(this,e); }
        }).dimensions(x+180,y+11,50,20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal(Ui.t("Выбор","Select")), b -> {
            if (!GithubAccount.connected()) { account(); return; }
            GitCraft.task(this,Ui.t("Получаем список репозиториев…","Loading repositories…"),GithubAccount::repositories,names ->
                client.setScreen(new ChoiceScreen(this,Ui.t("Репозитории GitCraft","GitCraft repositories"),names,s -> {
                    repoValue=s;
                    if (folderValue.isBlank()) folderValue=s.substring(s.indexOf('/')+1);
                })));
        }).dimensions(x+180,y+52,50,20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal(GithubAccount.connected() ? Ui.t("Аккаунт GitHub","GitHub account") : Ui.t("Подключить GitHub","Connect GitHub")), b -> account())
                .dimensions(x,y+130,230,20).build());
        folder.setChangedListener(value -> folderValue = value);
        repo.setChangedListener(value -> repoValue = value);
        addDrawableChild(ButtonWidget.builder(Text.literal(Ui.t("Открыть мир","Open world")), b -> submit(false))
                .dimensions(x, y + 80, 112, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal(Ui.t("Кто играет?","Who plays?")), b -> submit(true))
                .dimensions(x + 118, y + 80, 112, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal(Ui.t("Назад","Back")), b -> close())
                .dimensions(x,y+106,230,20).build());
        setInitialFocus(folder);
    }
    private TextFieldWidget field(int x, int y, String label, String value) {
        var input = new TextFieldWidget(textRenderer, x, y, 176, 20, Text.literal(label));
        input.setMaxLength(150);
        input.setText(value);
        return addDrawableChild(input);
    }

    private void submit(boolean inspect) {
        if (!GithubAccount.connected()) { account(); return; }
        String name = folder.getText().strip();
        try {
            GitCraft.validateFolder(name);
            Path settings = GitCraft.home(name).resolve("binding.properties");
            String remote = repo.getText().isBlank() && Files.exists(settings)
                    ? Disk.read(settings).getProperty("origin") : GitCraft.origin(repo.getText().strip());
            if (!inspect) {
                if (Files.exists(settings)) GitCraft.open(this,name,remote);
                else client.setScreen(new ConfirmScreen(yes -> {
                    if (yes) GitCraft.open(this,name,remote); else client.setScreen(this);
                },Text.literal(Ui.t("Подключить мир к GitHub?","Connect world to GitHub?")),Text.literal(Ui.t("Файлы мира «","World “")+name+Ui.t("» и ник будут отправляться в ","” and your username will be uploaded to ")+remote+Ui.t(" каждые "," every ")+Options.minutes+Ui.t(" минут и при выходе. В публичном репозитории их сможет скачать любой."," min and on exit. Anyone can download a public repository."))));
                return;
            }
            inspect(this,remote);
        } catch (Exception e) { GitCraft.error(this,e); }
    }

    static void inspect(Screen screen,String remote) {
        var client=GitCraft.mc();
        Text title=Text.literal("GitCraft");
        try {
            GitCraft.task(screen, Ui.t("Проверяем состояние мира…","Checking world…"), () -> GithubAccount.worldState(remote),
                    state -> {
                        if (!state.busy() || state.expired()) {
                            client.setScreen(new NoticeScreen(() -> client.setScreen(screen), title,
                                    Text.literal(state.sha().isEmpty() ? Ui.t("В репозитории ещё нет мира","No world in this repository yet") : Ui.t("Мир свободен","Available"))));
                            return;
                        }
                        client.setScreen(new ConfirmScreen(yes -> {
                            if (!yes) { client.setScreen(screen); return; }
                            GitCraft.task(screen, Ui.t("Снимаем блокировку…","Releasing…"), () -> GithubAccount.release(remote, state),
                                    ignored -> client.setScreen(new NoticeScreen(() -> client.setScreen(screen), title,
                                            Text.literal(Ui.t("Мир освобождён","World released")))), java.util.concurrent.ForkJoinPool.commonPool());
                        }, Text.literal(Ui.t("Мир занят: ","Currently playing: ") + state.nick()),
                            Text.literal(Ui.t("Снять блокировку вручную? Сначала убедитесь, что игра на первом устройстве закрыта. Доступной станет последняя отправленная копия.","Release the lock? Make sure the other game has stopped. Only the last uploaded save will be available.")),
                            Text.literal(Ui.t("Снять блокировку","Release lock")), Text.literal(Ui.t("Назад","Back"))));
                    }, java.util.concurrent.ForkJoinPool.commonPool());
        } catch (Exception e) { GitCraft.error(screen, e); }
    }

    private void account() {
        try { client.setScreen(new AccountScreen(this)); } catch (IOException e) { GitCraft.error(this,e); }
    }

    @Override public void tick() { folder.tick(); repo.tick(); }
    @Override public void close() { client.setScreen(parent); }
    @Override public void render(DrawContext c, int mx, int my, float delta) {
        renderBackground(c);
        int x = width / 2 - 115, y = Math.max(21, height / 2 - 70);
        c.drawCenteredTextWithShadow(textRenderer, title, width / 2, y - 18, 0xffffff);
        c.drawTextWithShadow(textRenderer, Ui.t("Имя папки мира в saves","Folder name in saves"), x, y, 0xffffff);
        c.drawTextWithShadow(textRenderer, Ui.t("GitHub (владелец/репозиторий)","GitHub (owner/repository)"), x, y + 41, 0xffffff);
        super.render(c, mx, my, delta);
    }
}

