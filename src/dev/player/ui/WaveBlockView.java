package dev.player.ui;

import android.content.Context;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

public final class WaveBlockView extends LinearLayout {
    private final SongWave wave;
    private final TextView elapsed, total;
    private boolean seeking;
    private long seekAt, target = -1;

    public WaveBlockView(Context c, java.util.function.IntConsumer seek) {
        super(c);
        setOrientation(VERTICAL);
        wave = new SongWave(c);
        addView(wave, new LayoutParams(-1, 0, 1));
        LinearLayout times = new LinearLayout(c);
        elapsed = time(c, Gravity.START);
        total = time(c, Gravity.END);
        times.addView(elapsed, new LayoutParams(0, -1, 1));
        times.addView(total, new LayoutParams(0, -1, 1));
        addView(times, new LayoutParams(-1, Ui.dpi(22)));
        wave.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) { seeking = true; }
            public void onStopTrackingTouch(SeekBar bar) {
                seeking = false;
                commit(bar.getProgress());
            }
            public void onProgressChanged(SeekBar bar, int ms, boolean user) {
                String label = dev.player.LibraryPages.formatTime(ms);
                if (!label.contentEquals(elapsed.getText())) elapsed.setText(label);
                if (user && !seeking) commit(ms);
            }
            private void commit(int ms) {
                target = ms;
                seekAt = android.os.SystemClock.uptimeMillis();
                seek.accept(ms);
            }
        });
    }

    private static TextView time(Context c, int gravity) {
        TextView label = new TextView(c);
        label.setTextColor(Ui.TEXT_SECONDARY);
        label.setTextSize(12);
        label.setFontFeatureSettings("tnum");
        label.setGravity(gravity | Gravity.CENTER_VERTICAL);
        label.setText("0:00");
        return label;
    }

    public void setPosition(int ms, int duration) {
        if (seeking) return;
        if (target >= 0 && duration == wave.getMax() && android.os.SystemClock.uptimeMillis() - seekAt < 1000
                && Math.abs(ms - target) > 1000) return;
        target = -1;
        int length = Math.max(0, duration), shown = wave.getProgress();
        boolean changed = length != wave.getMax();
        if (changed) {
            wave.setMax(length);
            total.setText(dev.player.LibraryPages.formatTime(duration));
        }
        // Draw again only when the time label or the number of bright bars changes.
        if (changed || ms / 1000 != shown / 1000 || wave.brightBars(ms) != wave.brightBars(shown)) wave.setProgress(ms);
    }

    public void setWave(float[] values) {
        if (values == null) target = -1;
        wave.setWave(values);
    }
}
