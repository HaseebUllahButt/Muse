package dev.player.ui;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;

/** Draws one bitmap centre-cropped into a rounded rect; the shader is made once per bitmap, never in onDraw. */
final class LibArtPainter {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Matrix matrix = new Matrix();
    private Bitmap bmp;
    private BitmapShader shader;
    private float lastL, lastT, lastW = -1, lastH = -1;

    /** Sets the bitmap (null clears); returns true when it changed. */
    boolean setBitmap(Bitmap b) {
        if (b == bmp) return false;
        bmp = b;
        shader = b == null ? null : new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        paint.setShader(shader);
        lastW = -1;
        return true;
    }

    Bitmap bitmap() { return bmp; }

    boolean has() { return bmp != null && !bmp.isRecycled() && bmp.getWidth() > 0 && bmp.getHeight() > 0; }

    /** Draws the bitmap into r with the given corner radius and alpha (0..255). */
    void draw(Canvas c, RectF r, float radius, int alpha) {
        if (!has()) return;
        float w = r.width(), h = r.height();
        if (w != lastW || h != lastH || r.left != lastL || r.top != lastT) {
            float bw = bmp.getWidth(), bh = bmp.getHeight();
            float s = Math.max(w / bw, h / bh);
            matrix.setScale(s, s);
            matrix.postTranslate(r.left + (w - bw * s) / 2f, r.top + (h - bh * s) / 2f);
            shader.setLocalMatrix(matrix);
            lastW = w; lastH = h; lastL = r.left; lastT = r.top;
        }
        paint.setAlpha(alpha);
        c.drawRoundRect(r, radius, radius, paint);
    }
}
