package dev.player.fx;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

import dev.player.ui.Ui;

/** Line icons for outputs (phone speaker, headphones, USB, Bluetooth, all devices), 24-unit grid. */
final class DeviceIcon extends Drawable {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final int size;

    DeviceIcon(int kind, int color, float sizeDp) {
        size = Ui.dpi(sizeDp);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.9f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(color);
        RectF r = new RectF();
        switch (kind) {
            case AudioOutputs.KIND_WIRED:
                r.set(4, 4, 20, 20);
                path.addArc(r, 180, 180);
                path.moveTo(4, 12); path.lineTo(4, 14);
                path.moveTo(20, 12); path.lineTo(20, 14);
                path.addRoundRect(new RectF(3, 13.5f, 8, 20.5f), 2, 2, Path.Direction.CW);
                path.addRoundRect(new RectF(16, 13.5f, 21, 20.5f), 2, 2, Path.Direction.CW);
                break;
            case AudioOutputs.KIND_BT:
                path.moveTo(6.5f, 7.5f); path.lineTo(17, 16.5f); path.lineTo(12, 21);
                path.lineTo(12, 3); path.lineTo(17, 7.5f); path.lineTo(6.5f, 16.5f);
                break;
            case AudioOutputs.KIND_USB:
                path.moveTo(12, 3); path.lineTo(12, 18);
                path.moveTo(10, 5.5f); path.lineTo(12, 3); path.lineTo(14, 5.5f);
                path.moveTo(12, 14); path.lineTo(7, 11); path.lineTo(7, 8.5f);
                path.moveTo(12, 12); path.lineTo(17, 9.5f); path.lineTo(17, 7.5f);
                path.addCircle(7, 7.5f, 1.2f, Path.Direction.CW);
                path.addRect(new RectF(16, 5.5f, 18, 7.5f), Path.Direction.CW);
                path.addCircle(12, 19.5f, 1.8f, Path.Direction.CW);
                break;
            case AudioOutputs.KIND_ALL:
                path.addRoundRect(new RectF(4, 4, 11, 11), 2, 2, Path.Direction.CW);
                path.addRoundRect(new RectF(13, 4, 20, 11), 2, 2, Path.Direction.CW);
                path.addRoundRect(new RectF(4, 13, 11, 20), 2, 2, Path.Direction.CW);
                path.addRoundRect(new RectF(13, 13, 20, 20), 2, 2, Path.Direction.CW);
                break;
            default:   // phone speaker
                path.addRoundRect(new RectF(6.5f, 2.5f, 17.5f, 21.5f), 2.5f, 2.5f, Path.Direction.CW);
                path.addCircle(12, 15, 2.6f, Path.Direction.CW);
                path.moveTo(11, 6.5f); path.lineTo(13, 6.5f);
        }
    }

    @Override public void draw(Canvas c) {
        android.graphics.Rect b = getBounds();
        c.save();
        c.translate(b.left, b.top);
        c.scale(b.width() / 24f, b.height() / 24f);
        c.drawPath(path, p);
        c.restore();
    }

    @Override public int getIntrinsicWidth() { return size; }
    @Override public int getIntrinsicHeight() { return size; }
    @Override public void setAlpha(int a) { p.setAlpha(a); }
    @Override public void setColorFilter(ColorFilter cf) { p.setColorFilter(cf); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
