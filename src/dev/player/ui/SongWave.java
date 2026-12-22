package dev.player.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.widget.SeekBar;

/** A full track timeline. Android handles taps, drags and accessibility actions. */
public final class SongWave extends SeekBar {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float[] samples;

    public SongWave(Context context) {
        super(context);
        setContentDescription("Song position");
        setPadding(0, 0, 0, 0);
        setThumb(null);
        setBackground(null);
    }

    public void setWave(float[] values) {
        samples = values;
        invalidate();
    }

    int brightBars(int ms) { return (int) Math.ceil(ms * 64f / Math.max(1, getMax())); }

    @Override protected void onDraw(Canvas canvas) {
        float step = getWidth() / 64f, radius = step * .34f;
        float mid = getHeight() / 2f;
        int played = brightBars(getProgress());
        for (int i = 0; i < 64; i++) {
            float value = samples == null || samples.length == 0 ? 0 : samples[i * samples.length / 64];
            float height = mid * (.14f + .72f * value);
            float x = step * (i + .5f);
            paint.setColor(i < played ? 0xFFFFFFFF : 0x40FFFFFF);
            canvas.drawRoundRect(x - radius, mid - height, x + radius, mid + height, radius, radius, paint);
        }
    }
}
