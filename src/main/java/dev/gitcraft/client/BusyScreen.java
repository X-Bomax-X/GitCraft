package dev.gitcraft.client;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.text.Text;

final class BusyScreen extends Screen {
    private record Stage(String label, int percent) {}
    private volatile Stage stage;
    void progress(String label, int percent) { stage = new Stage(label, percent); }
    BusyScreen(String title) { super(Text.literal(title)); }
    @Override public boolean shouldCloseOnEsc() { return false; }
    @Override public void render(DrawContext c, int x, int y, float delta) {
        renderBackground(c);
        Stage current = stage;
        if (current == null) {
            c.drawCenteredTextWithShadow(textRenderer, title, width / 2, height / 2, 0xffffff);
            return;
        }
        int w = Math.min(200, width - 24), left = (width - w) / 2, yBar = height / 2 + 5;
        int percent = current.percent();
        String caption=current.label();
        if (caption.startsWith("Скачиваем мир")) caption=caption.replace("Скачиваем мир",Ui.t("Скачиваем мир","Downloading"));
        if (caption.startsWith("Распаковываем")) caption=Ui.t("Распаковываем мир","Unpacking");
        if (caption.startsWith("Проверяем")) caption=Ui.t("Проверяем файлы","Checking files");
        if (caption.startsWith("Подключаемся")) caption=Ui.t("Подключаемся","Connecting");
        String label = caption + (percent >= 0 ? "  " + percent + "%" : "…");
        c.drawCenteredTextWithShadow(textRenderer, label, width / 2, yBar - 15, 0xffffff);
        c.fill(left, yBar, left + w, yBar + 6, 0xff393939);
        int start = percent >= 0 ? 0 : (int)(net.minecraft.util.Util.getMeasuringTimeMs() / 12 % w);
        int end = percent >= 0 ? w * percent / 100 : Math.min(w, start + w / 5);
        c.fill(left + start, yBar + 1, left + end, yBar + 5, 0xff76bd4b);
    }
}

