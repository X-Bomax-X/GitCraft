package dev.gitcraft.client;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.*;
import net.minecraft.text.Text;
import net.minecraft.util.Util;
import java.io.IOException;
import java.util.concurrent.*;

final class AccountScreen extends Screen {
    private final Screen parent;
    private String id;
    private GithubAccount.Device device;
    private long next;
    private int interval;
    private boolean checking;
    private TextFieldWidget field;

    AccountScreen(Screen parent) throws IOException {
        super(Text.literal(Ui.t("Подключить GitHub","Connect GitHub")));
        this.parent = parent;
        id = GithubAccount.clientId();
    }

    private void button(String text, int y, Runnable action) {
        addDrawableChild(ButtonWidget.builder(Text.literal(text), b -> action.run())
                .dimensions(width/2-115,y,230,20).build());
    }
    private void browse(String url) { Util.getOperatingSystem().open(url); }
    @Override protected void init() {
        int y = height/2 - 35;
        if (device != null) {
            button(Ui.t("Открыть github.com/login/device","Open github.com/login/device"),y+32,() -> browse("https://github.com/login/device"));
        } else {
            field = addDrawableChild(new TextFieldWidget(textRenderer,width/2-115,y,230,20,Text.literal("Client ID")));
            field.setMaxLength(64);
            field.setText(id);
            field.setChangedListener(s -> id = s.strip());
            button(Ui.t("Войти через GitHub","Sign in with GitHub"),y+24,() -> GitCraft.task(this,Ui.t("Запрашиваем код входа…","Requesting device code…"),() -> GithubAccount.begin(id),d -> {
                device = d;
                interval = Math.max(1,d.interval());
                next = System.currentTimeMillis()+interval*1000L;
                client.setScreen(this);
                browse("https://github.com/login/device");
            }));
            button(Ui.t("Автору: зарегистрировать GitHub App","Register a GitHub App"),y+48,() -> browse("https://github.com/settings/apps/new?contents=write&webhook_active=false"));
            if (GithubAccount.connected()) button(Ui.t("Выйти из аккаунта на устройстве","Sign out on this device"),y+72,() -> {
                try { GithubAccount.logout(); close(); } catch (IOException e) { GitCraft.error(parent,e); }
            });
        }
        button(Ui.t("Назад","Back"),Math.min(height-21,y+98),this::close);
    }
    @Override public void tick() {
        if (device == null) { field.tick(); return; }
        if (checking || System.currentTimeMillis() < next) return;
        if (System.currentTimeMillis() >= device.deadline()) {
            GitCraft.error(parent,new IOException(Ui.t("Код истёк. Запросите новый","Code expired. Request a new one"))); return;
        }
        checking = true;
        var d = device;
        CompletableFuture.supplyAsync(() -> {
            try { return GithubAccount.poll(d); } catch (IOException e) { throw new CompletionException(e); }
        }).whenComplete((json,error) -> client.execute(() -> {
            if (client.currentScreen != this || device != d) return;
            checking = false;
            if (error != null) { GitCraft.error(parent,new IOException(Ui.t("Ошибка соединения с GitHub","GitHub connection error"),error)); return; }
            if (json.has("access_token")) {
                try { GithubAccount.accept(d.id(),json); close(); }
                catch (Exception e) { GitCraft.error(parent,e); }
                return;
            }
            String status = json.has("error") ? json.get("error").getAsString() : "";
            if (status.equals("slow_down")) interval += 5;
            else if (!status.equals("authorization_pending")) {
                GitCraft.error(parent,new IOException(Ui.t("Вход не подтверждён: ","Sign-in failed: ")+status)); return;
            }
            next = System.currentTimeMillis()+interval*1000L;
        }));
    }
    @Override public void close() { client.setScreen(parent); }
    @Override public void render(DrawContext c,int mx,int my,float delta) {
        renderBackground(c);
        int y = height/2-35;
        c.drawCenteredTextWithShadow(textRenderer,title,width/2,y-35,0xffffff);
        c.drawCenteredTextWithShadow(textRenderer,device == null ? Ui.t("Публичный Client ID приложения GitCraft","GitCraft public Client ID") : Ui.t("Введите на сайте GitHub этот код","Enter this code on GitHub"),width/2,y-14,0xffffff);
        if (device != null) c.drawCenteredTextWithShadow(textRenderer,device.code(),width/2,y+7,0xffffff);
        super.render(c,mx,my,delta);
    }
}
