package dev.player.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** Our own line/solid icons drawn with Path on a 24-unit grid (2-unit rounded strokes), handed out as Drawables. */
public final class Icons {
    private Icons() {}

    public static final int PLAY = 0, PAUSE = 1, NEXT = 2, PREV = 3, SHUFFLE = 4, REPEAT = 5, REPEAT_ONE = 6,
            LIBRARY = 7, EQ = 8, SEARCH = 9, MENU = 10, MORE = 11, LYRICS = 12, SLEEP = 13, BACK = 14,
            FOLDER = 15, ALBUM = 16, ARTIST = 17, PLAYLIST = 18, QUEUE = 19, SONG = 20, SCROLL_TOP = 21,
            REWIND = 22, FFWD = 23, CAT_PREV = 24, CAT_NEXT = 25, SETTINGS = 26, INFO = 27, CLOSE = 28,
            REFRESH = 29, TIMER = 30, WARNING = 31, CHECK = 32, CHEVRON = 33, HEART = 34, HEART_FILLED = 35,
            PEOPLE = 36, DELETE = 37, MIC = 38;
    /** Number of icon types. */
    public static final int COUNT = 39;

    private static final float STROKE = 2f;
    /** Small stroke on solid shapes so their corners come out rounded. */
    private static final float FILL_ROUND = 1.5f;
    private static final Path[] STROKES = new Path[COUNT];
    private static final Path[] FILLS = new Path[COUNT];
    private static final boolean[] BUILT = new boolean[COUNT];

    /** Makes an icon drawable of the given type, colour and size (dp); its bounds default to that size. */
    public static IconDrawable make(Context c, int type, int color, float sizeDp) {
        float d = c.getResources().getDisplayMetrics().density;
        return new IconDrawable(type, color, Math.round(sizeDp * d));
    }

    /** A Drawable that paints one icon scaled to its bounds. */
    public static final class IconDrawable extends Drawable {
        private final Path stroke, fill;
        private final Paint sp = new Paint(Paint.ANTI_ALIAS_FLAG), fp = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int size;
        private int color, alpha = 255;

        IconDrawable(int type, int color, int sizePx) {
            synchronized (Icons.class) {
                if (!BUILT[type]) build(type);
                stroke = STROKES[type];
                fill = FILLS[type];
            }
            size = sizePx;
            sp.setStyle(Paint.Style.STROKE);
            sp.setStrokeWidth(STROKE);
            sp.setStrokeCap(Paint.Cap.ROUND);
            sp.setStrokeJoin(Paint.Join.ROUND);
            fp.setStyle(Paint.Style.FILL_AND_STROKE);
            fp.setStrokeWidth(FILL_ROUND);
            fp.setStrokeJoin(Paint.Join.ROUND);
            fp.setStrokeCap(Paint.Cap.ROUND);
            this.color = color;
            applyColor();
            setBounds(0, 0, sizePx, sizePx);
        }

        /** Sets the icon colour (its alpha multiplies with setAlpha). */
        public void setColor(int c) { if (c != color) { color = c; applyColor(); } }

        /** Returns the icon colour. */
        public int getColor() { return color; }

        private void applyColor() {
            int a = Color.alpha(color) * alpha / 255;
            sp.setColor(color); sp.setAlpha(a);
            fp.setColor(color); fp.setAlpha(a);
            invalidateSelf();
        }

        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            if (b.isEmpty() || alpha == 0) return;
            int save = c.save();
            c.translate(b.left, b.top);
            c.scale(b.width() / 24f, b.height() / 24f);
            if (fill != null) c.drawPath(fill, fp);
            if (stroke != null) c.drawPath(stroke, sp);
            c.restoreToCount(save);
        }

        @Override public void setAlpha(int a) { if (a != alpha) { alpha = a; applyColor(); } }
        @Override public int getAlpha() { return alpha; }
        @Override public void setColorFilter(ColorFilter cf) { sp.setColorFilter(cf); fp.setColorFilter(cf); invalidateSelf(); }
        @Override public void setTintList(ColorStateList t) { if (t != null) setColor(t.getDefaultColor()); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
    }

    // ---- path building (24-unit grid) ----

    private static void build(int type) {
        Path s = new Path(), f = new Path();
        RectF r = new RectF();
        switch (type) {
            case PLAY:
                tri(f, 7.5f, 5.5f, 18.5f, 12f, 7.5f, 18.5f);
                break;
            case PAUSE:
                rrect(f, r, 6.5f, 5.5f, 10f, 18.5f, 1f);
                rrect(f, r, 14f, 5.5f, 17.5f, 18.5f, 1f);
                break;
            case NEXT:
                tri(f, 5.5f, 6f, 14.5f, 12f, 5.5f, 18f);
                rrect(f, r, 16.5f, 6f, 18.5f, 18f, 0.5f);
                break;
            case PREV:
                tri(f, 18.5f, 6f, 9.5f, 12f, 18.5f, 18f);
                rrect(f, r, 5.5f, 6f, 7.5f, 18f, 0.5f);
                break;
            case SHUFFLE:
                s.moveTo(3, 7); s.lineTo(6.5f, 7);
                s.cubicTo(9, 7, 10.5f, 8.5f, 12, 12);
                s.cubicTo(13.5f, 15.5f, 15, 17, 17.5f, 17); s.lineTo(21, 17);
                s.moveTo(3, 17); s.lineTo(6.5f, 17);
                s.cubicTo(9, 17, 10.5f, 15.5f, 12, 12);
                s.cubicTo(13.5f, 8.5f, 15, 7, 17.5f, 7); s.lineTo(21, 7);
                poly(s, 18, 4, 21, 7, 18, 10);
                poly(s, 18, 14, 21, 17, 18, 20);
                break;
            case REPEAT:
            case REPEAT_ONE:
                s.moveTo(4, 12); s.lineTo(4, 10);
                r.set(4, 7, 10, 13); s.arcTo(r, 180, 90, false);
                s.lineTo(20, 7);
                poly(s, 17, 4, 20, 7, 17, 10);
                s.moveTo(20, 12); s.lineTo(20, 14);
                r.set(14, 11, 20, 17); s.arcTo(r, 0, 90, false);
                s.lineTo(4, 17);
                poly(s, 7, 14, 4, 17, 7, 20);
                if (type == REPEAT_ONE) poly(s, 11, 10.8f, 12.5f, 10, 12.5f, 14.2f);
                break;
            case LIBRARY:
                r.set(8, 3, 21, 16); s.addRoundRect(r, 2, 2, Path.Direction.CW);
                s.moveTo(4, 7); s.lineTo(4, 18);
                s.quadTo(4, 21, 7, 21); s.lineTo(17, 21);
                f.addCircle(13, 12.5f, 1.4f, Path.Direction.CW);
                poly(s, 14.6f, 12.5f, 14.6f, 7, 17, 7);
                break;
            case EQ:
                s.moveTo(6, 4); s.lineTo(6, 20);
                s.moveTo(12, 4); s.lineTo(12, 20);
                s.moveTo(18, 4); s.lineTo(18, 20);
                f.addCircle(6, 14, 2.25f, Path.Direction.CW);
                f.addCircle(12, 9, 2.25f, Path.Direction.CW);
                f.addCircle(18, 15, 2.25f, Path.Direction.CW);
                break;
            case SEARCH:
                s.addCircle(10.5f, 10.5f, 6, Path.Direction.CW);
                s.moveTo(15, 15); s.lineTo(20, 20);
                break;
            case MENU:
                f.addCircle(12, 5, 1.25f, Path.Direction.CW);
                f.addCircle(12, 12, 1.25f, Path.Direction.CW);
                f.addCircle(12, 19, 1.25f, Path.Direction.CW);
                break;
            case MORE:
                f.addCircle(5, 12, 1.25f, Path.Direction.CW);
                f.addCircle(12, 12, 1.25f, Path.Direction.CW);
                f.addCircle(19, 12, 1.25f, Path.Direction.CW);
                break;
            case LYRICS:
                r.set(3.5f, 4, 20.5f, 17); s.addRoundRect(r, 3, 3, Path.Direction.CW);
                poly(s, 8, 17, 8, 20.5f, 12, 17);
                s.moveTo(7.5f, 9); s.lineTo(16.5f, 9);
                s.moveTo(7.5f, 12.5f); s.lineTo(13.5f, 12.5f);
                break;
            case SLEEP: {
                Path big = new Path(), cut = new Path();
                big.addCircle(11, 13, 8, Path.Direction.CW);
                cut.addCircle(16.5f, 7.5f, 6.5f, Path.Direction.CW);
                f.op(big, cut, Path.Op.DIFFERENCE);
                break;
            }
            case BACK:
                s.moveTo(20, 12); s.lineTo(4.5f, 12);
                poly(s, 11, 5, 4, 12, 11, 19);
                break;
            case FOLDER:
                s.moveTo(3, 7.5f);
                s.quadTo(3, 5, 5.5f, 5); s.lineTo(9.5f, 5); s.lineTo(12, 7.5f); s.lineTo(18.5f, 7.5f);
                s.quadTo(21, 7.5f, 21, 10); s.lineTo(21, 16.5f);
                s.quadTo(21, 19, 18.5f, 19); s.lineTo(5.5f, 19);
                s.quadTo(3, 19, 3, 16.5f); s.close();
                break;
            case ALBUM:
                s.addCircle(12, 12, 9, Path.Direction.CW);
                f.addCircle(12, 12, 1.75f, Path.Direction.CW);
                break;
            case ARTIST:
                s.addCircle(12, 8, 4, Path.Direction.CW);
                s.moveTo(4.5f, 20);
                s.cubicTo(4.5f, 16.5f, 7.5f, 14, 12, 14);
                s.cubicTo(16.5f, 14, 19.5f, 16.5f, 19.5f, 20);
                break;
            case PLAYLIST:
                s.moveTo(3.5f, 6); s.lineTo(15.5f, 6);
                s.moveTo(3.5f, 11); s.lineTo(15.5f, 11);
                s.moveTo(3.5f, 16); s.lineTo(10.5f, 16);
                s.addCircle(16, 18, 2, Path.Direction.CW);
                poly(s, 18, 18, 18, 9.5f, 21, 9.5f);
                break;
            case QUEUE:
                s.moveTo(3.5f, 6); s.lineTo(20.5f, 6);
                s.moveTo(3.5f, 11); s.lineTo(20.5f, 11);
                s.moveTo(3.5f, 16); s.lineTo(11, 16);
                tri(f, 15, 13.5f, 20.5f, 16.75f, 15, 20);
                break;
            case SONG:
                f.addCircle(8.5f, 17, 2.75f, Path.Direction.CW);
                s.moveTo(11.5f, 17); s.lineTo(11.5f, 4.5f); s.lineTo(18.5f, 6.5f);
                s.lineTo(18.5f, 9.5f); s.lineTo(11.5f, 7.5f);
                break;
            case SCROLL_TOP:
                s.moveTo(5, 4); s.lineTo(19, 4);
                s.moveTo(12, 20); s.lineTo(12, 9);
                poly(s, 7, 13.5f, 12, 8.5f, 17, 13.5f);
                break;
            case REWIND:
                tri(f, 11.5f, 6.5f, 3.5f, 12f, 11.5f, 17.5f);
                tri(f, 20.5f, 6.5f, 12.5f, 12f, 20.5f, 17.5f);
                break;
            case FFWD:
                tri(f, 3.5f, 6.5f, 11.5f, 12f, 3.5f, 17.5f);
                tri(f, 12.5f, 6.5f, 20.5f, 12f, 12.5f, 17.5f);
                break;
            case CAT_PREV:
                s.moveTo(4.5f, 5); s.lineTo(4.5f, 19);
                poly(s, 13, 6, 7.5f, 12, 13, 18);
                poly(s, 19.5f, 6, 14, 12, 19.5f, 18);
                break;
            case CAT_NEXT:
                s.moveTo(19.5f, 5); s.lineTo(19.5f, 19);
                poly(s, 11, 6, 16.5f, 12, 11, 18);
                poly(s, 4.5f, 6, 10, 12, 4.5f, 18);
                break;
            case SETTINGS: {
                s.addCircle(12, 12, 3, Path.Direction.CW);
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI / 4 * i;
                    float c1 = (float) Math.cos(a), s1 = (float) Math.sin(a);
                    s.moveTo(12 + 6.5f * c1, 12 + 6.5f * s1);
                    s.lineTo(12 + 9f * c1, 12 + 9f * s1);
                }
                s.addCircle(12, 12, 6.5f, Path.Direction.CW);
                break;
            }
            case INFO:
                s.addCircle(12, 12, 9, Path.Direction.CW);
                s.moveTo(12, 11); s.lineTo(12, 16.5f);
                f.addCircle(12, 7.75f, 1.1f, Path.Direction.CW);
                break;
            case CLOSE:
                s.moveTo(6, 6); s.lineTo(18, 18);
                s.moveTo(18, 6); s.lineTo(6, 18);
                break;
            case MIC:
                r.set(9, 2, 15, 14);
                s.addRoundRect(r, 3, 3, Path.Direction.CW);
                r.set(5, 4, 19, 18);
                s.addArc(r, 0, 180);
                s.moveTo(12, 18); s.lineTo(12, 22);
                break;
            case REFRESH:
                r.set(4.5f, 4.5f, 19.5f, 19.5f);
                s.addArc(r, 15, 300);
                poly(s, 17.3f, 2.7f, 17.3f, 6.7f, 13.3f, 6.7f);
                break;
            case TIMER:
                s.addCircle(12, 13, 8, Path.Direction.CW);
                s.moveTo(12, 13); s.lineTo(12, 9);
                s.moveTo(9.5f, 2.5f); s.lineTo(14.5f, 2.5f);
                break;
            case WARNING:
                s.moveTo(12, 3.5f); s.lineTo(21, 19.5f); s.lineTo(3, 19.5f); s.close();
                s.moveTo(12, 9.5f); s.lineTo(12, 13.5f);
                f.addCircle(12, 16.5f, 1f, Path.Direction.CW);
                break;
            case CHECK:
                poly(s, 5, 12.5f, 9.5f, 17, 19, 7);
                break;
            case HEART:
            case HEART_FILLED: {
                Path h = type == HEART ? s : f;
                h.moveTo(12, 20);
                h.cubicTo(6.5f, 16, 3, 12.8f, 3, 9);
                h.cubicTo(3, 6.2f, 5.2f, 4, 7.8f, 4);
                h.cubicTo(9.6f, 4, 11.1f, 5, 12, 6.5f);
                h.cubicTo(12.9f, 5, 14.4f, 4, 16.2f, 4);
                h.cubicTo(18.8f, 4, 21, 6.2f, 21, 9);
                h.cubicTo(21, 12.8f, 17.5f, 16, 12, 20);
                h.close();
                break;
            }
            case PEOPLE:
                s.addCircle(9, 8.5f, 3.5f, Path.Direction.CW);
                s.moveTo(2.5f, 19.5f);
                s.cubicTo(2.5f, 16, 5.5f, 14, 9, 14);
                s.cubicTo(12.5f, 14, 15.5f, 16, 15.5f, 19.5f);
                s.moveTo(15.5f, 5.2f);
                s.cubicTo(17.5f, 5.6f, 18.5f, 7, 18.5f, 8.5f);
                s.cubicTo(18.5f, 10, 17.5f, 11.4f, 15.5f, 11.8f);
                s.moveTo(18, 14.3f);
                s.cubicTo(20, 15, 21.5f, 16.8f, 21.5f, 19.5f);
                break;
            case DELETE:
                s.moveTo(4, 6.5f); s.lineTo(20, 6.5f);
                s.moveTo(9, 6.5f); s.lineTo(9.5f, 3.5f); s.lineTo(14.5f, 3.5f); s.lineTo(15, 6.5f);
                s.moveTo(6, 6.5f); s.lineTo(7, 20.5f); s.lineTo(17, 20.5f); s.lineTo(18, 6.5f);
                s.moveTo(10, 10.5f); s.lineTo(10, 16.5f);
                s.moveTo(14, 10.5f); s.lineTo(14, 16.5f);
                break;
            case CHEVRON:
                poly(s, 9, 5.5f, 15.5f, 12, 9, 18.5f);
                break;
            default:
                break;
        }
        STROKES[type] = s.isEmpty() ? null : s;
        FILLS[type] = f.isEmpty() ? null : f;
        BUILT[type] = true;
    }

    private static void tri(Path p, float x1, float y1, float x2, float y2, float x3, float y3) {
        p.moveTo(x1, y1); p.lineTo(x2, y2); p.lineTo(x3, y3); p.close();
    }

    private static void poly(Path p, float x1, float y1, float x2, float y2, float x3, float y3) {
        p.moveTo(x1, y1); p.lineTo(x2, y2); p.lineTo(x3, y3);
    }

    private static void rrect(Path p, RectF r, float l, float t, float rt, float b, float rad) {
        r.set(l, t, rt, b);
        p.addRoundRect(r, rad, rad, Path.Direction.CW);
    }
}
