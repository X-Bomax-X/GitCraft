package dev.gitcraft.core;

import org.eclipse.jgit.lib.ProgressMonitor;

@FunctionalInterface
public interface DownloadProgress {
    DownloadProgress NONE = (label, percent) -> {};
    void show(String label, int percent);

    default ProgressMonitor monitor() {
        return new ProgressMonitor() {
            private int total, last;
            private long done;
            private String label;

            public void start(int tasks) {}
            public void beginTask(String title, int work) {
                label = "Скачиваем мир · " + title;
                total = work;
                done = 0;
                last = work > 0 ? 0 : -1;
                show(label, last);
            }
            public void update(int count) {
                done += count;
                if (total <= 0) return;
                int percent = (int)Math.min(100, 100L * done / total);
                if (percent != last) {
                    show(label, percent);
                    last = percent;
                }
            }
            public void endTask() {}
            public boolean isCancelled() { return false; }
            public void showDuration(boolean enabled) {}
        };
    }
}
