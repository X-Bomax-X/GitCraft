package dev.gitcraft.client;

import dev.gitcraft.core.*;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.*;
import net.minecraft.client.gui.screen.world.WorldIcon;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static dev.gitcraft.client.Ui.*;

final class Hub extends Screen {
    private static final ExecutorService STATUS=Executors.newFixedThreadPool(2,r->{
        Thread t=new Thread(r,"GitCraft status"); t.setDaemon(true); return t;
    });
    private static final Identifier LOGO=new Identifier("gitcraft","icon.png");
    private final Screen parent;
    private List<SetupScreen.Saved> saved;
    private int selected,first,rows,x,w;
    private final Map<String,WorldGit.Head> states=new HashMap<>();
    private final Set<String> failed=new HashSet<>();
    private final Map<String,WorldIcon> icons=new HashMap<>();
    private long refresh;
    private final List<ButtonWidget> actions=new ArrayList<>();

    Hub(Screen parent) { super(Text.literal("GitCraft")); this.parent=parent; }
    private SetupScreen.Saved item() { return saved.get(selected); }
    private Path home() { return GitCraft.home(item().folder()); }
    private String remote() { return "https://github.com/"+item().slug()+".git"; }
    private ButtonWidget button(int l,int top,int width,String label,Runnable action) {
        return addDrawableChild(ButtonWidget.builder(Text.literal(label),b->action.run()).dimensions(l,top,width,20).build());
    }
    @Override protected void init() {
        saved=SetupScreen.listSaved();
        selected=Math.max(0,Math.min(selected,saved.size()-1));
        w=Math.min(width-20,430); x=(width-w)/2;
        rows=Math.max(1,(height-111)/42);
        first=selected/rows*rows;
        button(x,9,65,"GitHub",()->{try {client.setScreen(new AccountScreen(this));}catch(Exception e){GitCraft.error(this,e);}});
        button(x+w-76,9,76,t("Настройки","Settings"),()->client.setScreen(new Preferences(this)));
        actions.clear();
        int col=(w-9)/4, bottom=height-72;
        actions.add(button(x,bottom,col,t("Играть","Play"),()->connected(()->GitCraft.open(this,item().folder(),remote()))));
        actions.add(button(x+col+3,bottom,col,t("История","History"),()->connected(()->history(1,null))));
        actions.add(button(x+2*(col+3),bottom,col,t("Статистика","Stats"),()->connected(this::stats)));
        actions.add(button(x+3*(col+3),bottom,w-3*(col+3),t("Кто играет?","Who plays?"),()->connected(()->SetupScreen.inspect(this,remote()))));
        actions.add(button(x,bottom+23,(w-4)/2,t("Управление миром","Manage world"),()->client.setScreen(new Manage(this,item()))));
        button(x+(w-4)/2+4,bottom+23,w-(w-4)/2-4,t("+ Добавить мир","+ Add world"),()->client.setScreen(new SetupScreen(this)));
        button(x,bottom+46,36,"‹",()->{selected=first-rows; clearAndInit();}).active=first>0;
        button(x+w-36,bottom+46,36,"›",()->{selected=first+rows;clearAndInit();}).active=first+rows<saved.size();
        button(x+40,bottom+46,w-80,t("Назад","Back"),this::close);
        for (var b:actions) b.active=!saved.isEmpty();
        refresh();
    }
    private void connected(Runnable action) {
        if (GithubAccount.connected()) action.run();
        else try {client.setScreen(new AccountScreen(this));}catch(Exception e){GitCraft.error(this,e);}
    }
    private void refresh() {
        refresh=System.nanoTime()+TimeUnit.SECONDS.toNanos(60);
        for (int i=first;i<Math.min(first+rows,saved.size());i++) {
            var entry=saved.get(i);
            String name=entry.folder();
            Path icon=GitCraft.saves().resolve(name).resolve("icon.png");
            if (!icons.containsKey(name) && Files.isRegularFile(icon)) {
                var texture=WorldIcon.forWorld(client.getTextureManager(),"gc-"+name);
                try (var stream=Files.newInputStream(icon)) {
                    texture.load(NativeImage.read(stream)); icons.put(name,texture);
                } catch(Exception e) { texture.close(); }
            }
            if (!GithubAccount.connected()) { failed.add(name); continue; }
            var mc=client;
            STATUS.execute(()->{
                try {
                    var state=GithubAccount.worldState(GitCraft.origin(entry.slug()));
                    mc.execute(()->{states.put(name,state);failed.remove(name);});
                } catch(Exception e) { mc.execute(()->failed.add(name)); }
            });
        }
    }
    @Override public void tick() { if (System.nanoTime()>=refresh) refresh(); }
    @Override public void removed() { icons.values().forEach(WorldIcon::close); icons.clear(); }
    @Override public void close() { client.setScreen(parent); }
    @Override public boolean mouseClicked(double mx,double my,int key) {
        if (key==0 && mx>=x && mx<x+w && my>=39 && my<39+42*rows) {
            int at=first+(int)(my-39)/42;
            if (at<saved.size()) { selected=at; return true; }
        }
        return super.mouseClicked(mx,my,key);
    }
    private void stats() {
        String url=remote(), folder=item().folder();
        Path dir=home();
        GitCraft.task(this,t("Статистика","Statistics"),()->{
            var info=GithubAccount.worldState(url);
            var lines=new ArrayList<String>();
            lines.add(t("Первое сохранение 1.0","First save in 1.0")+"   "+History.time(info.value("created")));
            lines.add(t("Последний игрок","Last host")+"   "+info.info().getProperty("last","—"));
            lines.add(t("Сохранений","Snapshots")+"   "+info.value("saves")+"     "+t("Сеансов","Sessions")+"   "+info.value("sessions"));
            lines.add(t("Мир","World")+"   "+History.mib(info.value("size"))+"     "+t("Кэш","Cache")+"   "+History.mib(CacheStorage.size(dir.resolve("cache-objects"))));
            lines.add(t("Новых блоков до сжатия","New data before compression")+"   "+History.mib(info.value("changed")));
            Path file=GitCraft.saves().resolve(folder).resolve("gitcraft/players.properties");
            if (Files.isRegularFile(file)) {
                var p=Disk.read(file);
                lines.add(t("Игроки · локальная копия","Players · local copy"));
                for (String key:new TreeSet<>(p.stringPropertyNames())) if(key.startsWith("ms."))
                    lines.add(key.substring(3)+"   "+History.duration(Long.parseLong(p.getProperty(key))/1000)+"   × "+p.getProperty("sessions."+key.substring(3),"0"));
            }
            return lines;
        },lines->client.setScreen(new Pages(this,t("Статистика","Statistics"),lines,null,null,null)));
    }
    private void history(int page,String anchor) {
        String url=remote();
        GitCraft.task(this,t("Читаем историю…","Reading history…"),()->History.list(url,page,anchor),h->{
            var labels=h.entries().stream().map(History.Version::label).toList();
            client.setScreen(new Pages(this,t("История · выбрать версию","History · select a version")+"   #"+page,
                labels,index->restore(h.head(),h.entries().get(index)),
                page==1?null:()->history(page-1,h.head()),h.more()?()->history(page+1,h.head()):null));
        });
    }
    private void restore(String head, History.Version v) {
        String name=item().folder(), actor=client.getSession().getUsername();
        Path dir=home();
        String url=remote();
        client.setScreen(new ConfirmScreen(yes->{
            if (!yes) {client.setScreen(this);return;}
            GitCraft.task(this,t("Сохраняем резервную копию и восстанавливаем…","Backing up and restoring…"),()->{
                try (var b=new Binding(dir,GitCraft.saves().resolve(name),WorldSession::check)) {
                    b.configure(url);
                    return b.rollback(head,v.sha(),actor,DownloadProgress.NONE);
                }
            },backup->client.setScreen(new NoticeScreen(()->client.setScreen(this),title,Text.literal(
                t("Версия восстановлена в GitHub. Нажмите «Играть» для загрузки. Копия: ","Restored on GitHub. Press Play to download. Backup: ")+backup))));
        },Text.literal(t("Восстановить мир для всех?","Restore this world for everyone?")),
        Text.literal(name+" · "+v.label()+" · "+t("Текущая версия будет сохранена отдельно.","The current version will be backed up."))));
    }
    @Override public void render(DrawContext c,int mx,int my,float delta) {
        renderBackground(c);
        c.fill(x-6,3,x+w+6,height-2,0xe9121822);
        c.drawCenteredTextWithShadow(textRenderer,"GitCraft",width/2,8,0x68efbd);
        c.drawCenteredTextWithShadow(textRenderer,"LAST COMMIT  /  1.0",width/2,21,0x91a7bc);
        if (saved.isEmpty()) c.drawCenteredTextWithShadow(textRenderer,t("Добавьте мир из папки или с GitHub","Add a local or GitHub world"),width/2,height/2-20,0xd4e7fc);
        for(int i=first;i<Math.min(first+rows,saved.size());i++) {
            var row=saved.get(i);
            String name=row.folder();
            var state=states.get(name);
            int y=39+(i-first)*42;
            boolean pending=Files.exists(GitCraft.home(name).resolve("pending.properties"));
            boolean busy=state!=null && state.busy() && !state.expired();
            boolean error=failed.contains(name);
            int color=pending?0xffcc66:error||state==null?0xa2b4c6:busy?0xff8776:0x61e6ae;
            String status=pending?t("Ожидает отправки","Pending sync"):error?(GithubAccount.connected()?t("Нет связи","Offline"):t("Нужен вход","Sign in")):state==null?"…":busy?
                    state.nick()+(state.value("since")==0?"":" · "+History.duration(Math.max(0,System.currentTimeMillis()-state.value("since"))/1000)):
                    t("Свободен","Available");
            String details=state==null||state.value("saved")==0?t("Папка · ","Folder · ")+name:state.info().getProperty("last","")+"   "+History.time(state.value("saved"))+"   "+History.mib(state.value("size"));
            c.fill(x,y,x+w,y+39,i==selected?0xff25444a:mx>=x&&mx<x+w&&my>=y&&my<y+39?0xff29384c:0xff1d2837);
            c.fill(x,y,x+3,y+39,i==selected?0xff71f5c5:0xff344454);
            c.drawTexture(icons.containsKey(name)?icons.get(name).getTextureId():LOGO,x+8,y+5,0,0,31,31,31,31);
            var label=alias(name);
            status=textRenderer.trimToWidth(status,w/2-20);
            int right=x+w-8-textRenderer.getWidth(status);
            c.drawTextWithShadow(textRenderer,status,right,y+5,color);
            c.drawTextWithShadow(textRenderer,textRenderer.trimToWidth(label,right-x-52),x+45,y+5,0xffffff);
            c.drawTextWithShadow(textRenderer,textRenderer.trimToWidth(row.slug(),w-55),x+45,y+17,0x9cdbce);
            c.drawTextWithShadow(textRenderer,textRenderer.trimToWidth(details,w-55),x+45,y+29,0xb5c6db);
        }
        super.render(c,mx,my,delta);
    }
}
