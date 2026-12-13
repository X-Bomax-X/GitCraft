package dev.gitcraft.client;

import dev.gitcraft.core.*;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.*;
import net.minecraft.client.gui.widget.*;
import net.minecraft.text.Text;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.function.IntConsumer;
import static dev.gitcraft.client.GitCraft.*;

final class Ui {
    private static volatile boolean english;
    private static final Map<String,String> labels=new HashMap<>();
    static void language() { english=!mc().getLanguageManager().getLanguage().startsWith("ru"); }
    static String t(String ru,String en) { return english ? en : ru; }
    static String alias(String folder) {
        return labels.computeIfAbsent(folder,name->{
            try {return Disk.read(home(name).resolve("binding.properties")).getProperty("label",name);}
            catch(IOException e){return name;}
        });
    }
    abstract static class Panel extends Screen {
        final Screen back;
        int left,w;
        Panel(Screen back,String title){super(Text.literal(title));this.back=back;}
        @Override protected void init(){w=Math.min(410,width-20);left=(width-w)/2;}
        ButtonWidget button(int x,int y,int width,String label,Runnable fn) {
            return addDrawableChild(ButtonWidget.builder(Text.literal(label),b->fn.run()).dimensions(x,y,width,20).build());
        }
        @Override public void close(){ client.setScreen(back); }
        @Override public void render(DrawContext c,int mx,int my,float delta){
            renderBackground(c);
            c.fill(left-6,4,left+w+6,height-4,0xe9121822);
            c.drawCenteredTextWithShadow(textRenderer,title,width/2,13,0x71f5c5);
            super.render(c,mx,my,delta);
        }
    }

    static final class Pages extends Panel {
        final List<String> lines;
        final IntConsumer click;
        final Runnable before,after;
        int page,rows;
        Pages(Screen back,String title,List<String> lines,IntConsumer click,Runnable before,Runnable after) {
            super(back,title);this.lines=lines;this.click=click;this.before=before;this.after=after;
        }
        @Override protected void init() {
            super.init();
            rows=Math.max(1,(height-64)/22);
            page=Math.min(page,Math.max(0,(lines.size()-1)/rows));
            for(int i=page*rows;i<Math.min(lines.size(),(page+1)*rows);i++) {
                int index=i;
                String value=lines.get(index);
                int y=30+(i%rows)*22;
                if(click!=null) button(left,y,w,textRenderer.trimToWidth(value,w-12),()->click.accept(index))
                        .setTooltip(net.minecraft.client.gui.tooltip.Tooltip.of(Text.literal(value)));
            }
            button(left,height-29,36,"‹",()->{if(page==0)before.run();else{page--;clearAndInit();}}).active=page>0||before!=null;
            button(left+w-36,height-29,36,"›",()->{if((page+1)*rows>=lines.size())after.run();else{page++;clearAndInit();}})
                    .active=(page+1)*rows<lines.size()||after!=null;
            button(left+40,height-29,w-80,t("Назад","Back"),this::close);
        }
        @Override public void render(DrawContext c,int mx,int my,float d) {
            super.render(c,mx,my,d);
            if(lines.isEmpty())c.drawCenteredTextWithShadow(textRenderer,t("На этой странице нет сохранений","No snapshots on this page"),width/2,50,0xffffff);
            if(click==null) for(int i=page*rows;i<Math.min(lines.size(),(page+1)*rows);i++){
                int y=30+(i%rows)*22;
                c.fill(left,y,left+w,y+20,i%2==0?0xff243343:0xff1a2734);
                c.drawTextWithShadow(textRenderer,textRenderer.trimToWidth(lines.get(i),w-10),left+5,y+6,0xe1ecfa);
                if (my>=y && my<y+20 && textRenderer.getWidth(lines.get(i))>w-10)
                    c.drawTooltip(textRenderer,Text.literal(lines.get(i)),mx,my);
            }
        }
    }

    static final class Manage extends Panel {
        final SetupScreen.Saved item;
        TextFieldWidget label;
        Manage(Screen back, SetupScreen.Saved item){super(back,t("Управление миром","Manage world"));this.item=item;}
        @Override protected void init(){
            super.init();
            String name=item.folder();
            Path dir=home(name);
            label=addDrawableChild(new TextFieldWidget(textRenderer,left,34,w,20,title));
            label.setMaxLength(80);
            label.setText(alias(name));
            button(left,60,w,t("Сохранить отображаемое имя","Save display name"),()->{
                try {
                    Path config=dir.resolve("binding.properties");
                    var p=Disk.read(config);
                    p.setProperty("label",label.getText().isBlank()?name:label.getText().strip());
                    Disk.write(config,p);
                    labels.remove(name); close();
                }catch(Exception e){error(this,e);}
            });
            button(left,84,w,t("Очистить кэш","Clear cache"),()->task(this,t("Очистка…","Cleaning…"),()->{
                try(var b=new Binding(dir,saves().resolve(name))) {b.cleanup();return b.cacheSize();}
            },n->client.setScreen(new NoticeScreen(()->client.setScreen(this),title,Text.literal("Cache · "+History.mib(n))))));
            button(left,108,w,t("Убрать из списка и отвязать","Remove from list and unlink"),()->client.setScreen(new ConfirmScreen(yes->{
                if(!yes){client.setScreen(this);return;}
                task(this,t("Отвязка…","Unlinking…"),()->{
                    try(var b=new Binding(dir,saves().resolve(name))) {b.detach();return true;}
                },ok->{labels.remove(name);close();});
            },Text.literal(t("Отвязать мир?","Unlink world?")),Text.literal(t("Мир останется в saves и на GitHub. Локальная игра больше не будет синхронизироваться.","Your save and GitHub copy will remain. Local play will no longer sync.")))));
            button(left,height-29,w,t("Назад","Back"),this::close);
        }
        @Override public void tick(){label.tick();}
    }

    static final class Preferences extends Panel {
        Preferences(Screen back){super(back,t("Настройки GitCraft","GitCraft settings"));}
        private static int cycle(int value,int... steps) {
            for(int step:steps) if(step>value)return step;
            return steps[0];
        }
        private void option(int i,String key,Object value,Runnable toggle){
            String v=value instanceof Boolean b ? (b?t("Да","On"):t("Нет","Off")):value.toString();
            button(left,29+i*21,w,key+"   ·   "+v,()->{
                toggle.run();
                try {Options.save();clearAndInit();}
                catch(IOException e){error(this,e);}
            });
        }
        @Override protected void init(){
            super.init();
            option(0,t("Сохранение, мин","Save interval, min"),Options.minutes,()->Options.minutes=cycle(Options.minutes,1,5,10,15,30,60));
            option(1,t("Блокировка, мин","Lease, min"),Options.lease,()->Options.lease=cycle(Options.lease,15,30,45,60,120));
            option(2,t("Кэш, МиБ","Cache, MiB"),Options.cacheMiB,()->Options.cacheMiB=cycle(Options.cacheMiB,0,256,512,768,1024,2048,4096));
            option(3,t("Индикатор","Sync indicator"),Options.hud,()->Options.hud=!Options.hud);
            option(4,t("Проверка модов","Check mods"),Options.checkMods,()->Options.checkMods=!Options.checkMods);
            option(5,t("Общий прогресс по нику","Share progress by name"),Options.merge,()->Options.merge=!Options.merge);
            option(6,t("Уведомления","Notifications"),Options.notifications,()->Options.notifications=!Options.notifications);
            option(7,t("Повторы при сбоях","Retry transfers"),Options.retry,()->Options.retry=!Options.retry);
            button(left,height-29,w,t("Назад","Back"),this::close);
        }
    }

    static final class ModWarning extends Panel {
        private final Runnable proceed,cancel;
        private final List<String> changes;
        ModWarning(List<String> changes,Runnable proceed,Runnable cancel){
            super(null,t("Сборка изменилась","Modpack changed"));
            this.changes=changes;this.proceed=proceed;this.cancel=cancel;
        }
        @Override public void close(){cancel.run();}
        @Override protected void init() {
            super.init();
            button(left,80,w,t("Показать изменения","Review changes")+" ("+changes.size()+")",
                    ()->client.setScreen(new Pages(this,title.getString(),changes,null,null,null)));
            button(left,106,(w-4)/2,t("Отмена","Cancel"),this::close);
            button(left+w/2+2,106,(w-4)/2,t("Продолжить","Continue"),proceed);
        }
        @Override public void render(DrawContext c,int mx,int my,float d){
            super.render(c,mx,my,d);
            c.drawCenteredTextWithShadow(textRenderer,t("Возможна потеря блоков и предметов.","Missing mods can cause item and block loss."),width/2,38,0xffbb67);
            c.drawCenteredTextWithShadow(textRenderer,t("− нет мода   + новый   → другая версия","− missing   + added   → version change"),width/2,57,0xe2edff);
        }
    }
}
