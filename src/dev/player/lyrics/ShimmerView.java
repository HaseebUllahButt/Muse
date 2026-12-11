package dev.player.lyrics;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

import dev.player.ui.Ui;

/** Loading placeholder: a few soft text-like bars with a light sweep moving across them. */
final class ShimmerView extends View {
    private static final float[] WIDTHS = {0.78f, 0.56f, 0.86f, 0.44f, 0.7f};
    private static final long SWEEP_MS = 1400;

    private final Paint base = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix m = new Matrix();
    private LinearGradient grad;

    ShimmerView(Context c) {
        super(c);
        base.setColor(0x1AFFFFFF);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        float band = Math.max(1, w * 0.45f);
        grad = new LinearGradient(0, 0, band, 0, new int[] {0x00FFFFFF, 0x24FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP);
        shine.setShader(grad);
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth() - getPaddingLeft() - getPaddingRight();
        float barH = Ui.dp(22), gap = Ui.dp(20), r = Ui.dp(8);
        float t = (SystemClock.uptimeMillis() % SWEEP_MS) / (float) SWEEP_MS;
        m.setTranslate(-w * 0.45f + t * (getWidth() + w * 0.45f), 0);
        grad.setLocalMatrix(m);
        float y = getPaddingTop();
        for (float f : WIDTHS) {
            float x0 = getPaddingLeft(), x1 = x0 + w * f;
            c.drawRoundRect(x0, y, x1, y + barH, r, r, base);
            c.drawRoundRect(x0, y, x1, y + barH, r, r, shine);
            y += barH + gap;
        }
        if (getVisibility() == VISIBLE && getAlpha() > 0) postInvalidateOnAnimation();
    }
}
