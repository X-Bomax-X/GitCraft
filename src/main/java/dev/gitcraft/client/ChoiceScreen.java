package dev.gitcraft.client;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;
import java.util.List;
import java.util.function.Consumer;

final class ChoiceScreen extends Screen {
    private final Screen parent;
    private final List<String> values;
    private final Consumer<String> choose;
    private int page;
    ChoiceScreen(Screen parent,String title,List<String> values,Consumer<String> choose) {
        super(Text.literal(title));
        this.parent=parent; this.values=values; this.choose=choose;
    }
    @Override protected void init() {
        int rows = Math.max(1,(height-66)/22);
        page=Math.min(page,Math.max(0,(values.size()-1)/rows));
        for (int i=page*rows; i<Math.min(values.size(),(page+1)*rows); i++) {
            String name=values.get(i);
            button(name,width/2-120,27+(i%rows)*22,240,() -> { choose.accept(name); close(); });
        }
        button("‹",width/2-120,height-26,40,() -> { page--; clearAndInit(); }).active=page>0;
        button(Ui.t("Назад","Back"),width/2-75,height-26,150,this::close);
        button("›",width/2+80,height-26,40,() -> { page++; clearAndInit(); }).active=(page+1)*rows<values.size();
    }
    private ButtonWidget button(String text,int x,int y,int w,Runnable action) {
        return addDrawableChild(ButtonWidget.builder(Text.literal(text),b -> action.run()).dimensions(x,y,w,20).build());
    }
    @Override public void close() { client.setScreen(parent); }
    @Override public void render(DrawContext c,int mx,int my,float delta) {
        renderBackground(c);
        c.drawCenteredTextWithShadow(textRenderer,title,width/2,8,0xffffff);
        if (values.isEmpty()) c.drawCenteredTextWithShadow(textRenderer,Ui.t("Список пуст","No items"),width/2,32,0xffffff);
        super.render(c,mx,my,delta);
    }
}
