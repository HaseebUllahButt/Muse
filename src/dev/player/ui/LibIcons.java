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

/**
 * Extra line icons for the library (menus, tiles, bars), in the same style as Icons: 24-unit grid, 2-unit rounded
 * strokes. Types below 100 are passed through to Icons, so one int can name either set.
 */
public final class LibIcons {
    private LibIcons() {}

    public static final int PLAY_NEXT = 100, ADD_QUEUE = 101, ADD_PLAYLIST = 102, STAR = 103, STAR_FILLED = 104,
            INFO = 105, SHARE = 106, DELETE = 107, CHECK = 108, CLOSE = 109, DRAG = 110, SORT = 111, EDIT = 112,
            GRID = 113, LIST = 114, GENRE = 115, YEAR = 116, ALBUM_ARTIST = 117, RECENT_ADDED = 118, HISTORY = 119,
            MOST_PLAYED = 120, SETTINGS = 121, EXCLUDE = 122, IMPORT = 123, EXPORT = 124, PLUS = 125, CHEVRON = 126,
            REMOVE = 127, PHONE = 128, SELECT = 129, RESCAN = 130, TIMER = 131, ARROW_UP = 132, ARROW_DOWN = 133,
            HEART = 134, HEART_FILLED = 135, MIX = 136;
    private static final int FIRST = 100, LAST = 136;

    private static final Path[] STROKES = new Path[LAST - FIRST + 1];
    private static final Path[] FILLS = new Path[LAST - FIRST + 1];
    private static final boolean[] BUILT = new boolean[LAST - FIRST + 1];

    /** Makes a drawable for any icon type (Icons.* or LibIcons.*), colour and size in dp. */
    public static Drawable make(Context c, int type, int color, float sizeDp) {
        if (type < FIRST) return Icons.make(c, type, color, sizeDp);
        float d = c.getResources().getDisplayMetrics().density;
        return new Icon(type, color, Math.round(sizeDp * d));
    }

    /** Sets the colour of a drawable made by make(). */
    public static void setColor(Drawable d, int color) {
        if (d instanceof Icon) ((Icon) d).setColor(color);
        else if (d instanceof Icons.IconDrawable) ((Icons.IconDrawable) d).setColor(color);
    }

    /** A drawable that paints one of the extra icons scaled to its bounds. */
    static final class Icon extends Drawable {
        private final Path stroke, fill;
        private final Paint sp = new Paint(Paint.ANTI_ALIAS_FLAG), fp = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int size;
        private int color, alpha = 255;

        Icon(int type, int color, int sizePx) {
            int i = type - FIRST;
            synchronized (LibIcons.class) {
                if (!BUILT[i]) build(type);
                stroke = STROKES[i];
                fill = FILLS[i];
            }
            size = sizePx;
            sp.setStyle(Paint.Style.STROKE);
            sp.setStrokeWidth(2f);
            sp.setStrokeCap(Paint.Cap.ROUND);
            sp.setStrokeJoin(Paint.Join.ROUND);
            fp.setStyle(Paint.Style.FILL_AND_STROKE);
            fp.setStrokeWidth(1.5f);
            fp.setStrokeJoin(Paint.Join.ROUND);
            this.color = color;
            applyColor();
            setBounds(0, 0, sizePx, sizePx);
        }

        void setColor(int c) { if (c != color) { color = c; applyColor(); } }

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

    private static void build(int type) {
        Path s = new Path(), f = new Path();
        RectF r = new RectF();
        switch (type) {
            case PLAY_NEXT:
                tri(f, 4, 4.5f, 9.5f, 7.5f, 4, 10.5f);
                line(s, 13, 7.5f, 20, 7.5f);
                line(s, 4, 13.5f, 20, 13.5f);
                line(s, 4, 18.5f, 20, 18.5f);
                break;
            case ADD_QUEUE:
                line(s, 4, 6, 20, 6);
                line(s, 4, 11, 20, 11);
                line(s, 4, 16, 11, 16);
                line(s, 17, 13, 17, 20);
                poly(s, 14, 17, 17, 20, 20, 17);
                break;
            case ADD_PLAYLIST:
                line(s, 4, 6, 16, 6);
                line(s, 4, 11, 16, 11);
                line(s, 4, 16, 11, 16);
                line(s, 17.5f, 12.5f, 17.5f, 20.5f);
                line(s, 13.5f, 16.5f, 21.5f, 16.5f);
                break;
            case STAR:
                star(s);
                break;
            case STAR_FILLED:
                star(f);
                break;
            case INFO:
                s.addCircle(12, 12, 9, Path.Direction.CW);
                line(s, 12, 11, 12, 16.5f);
                f.addCircle(12, 7.75f, 0.9f, Path.Direction.CW);
                break;
            case SHARE:
                s.addCircle(17.5f, 5.5f, 2.5f, Path.Direction.CW);
                s.addCircle(6.5f, 12, 2.5f, Path.Direction.CW);
                s.addCircle(17.5f, 18.5f, 2.5f, Path.Direction.CW);
                line(s, 8.7f, 10.7f, 15.3f, 6.8f);
                line(s, 8.7f, 13.3f, 15.3f, 17.2f);
                break;
            case DELETE:
                line(s, 4, 6.5f, 20, 6.5f);
                s.moveTo(9.5f, 6.5f); s.lineTo(9.5f, 4); s.lineTo(14.5f, 4); s.lineTo(14.5f, 6.5f);
                s.moveTo(6.5f, 6.5f); s.lineTo(7.3f, 18.5f);
                s.quadTo(7.5f, 20.5f, 9.5f, 20.5f); s.lineTo(14.5f, 20.5f);
                s.quadTo(16.5f, 20.5f, 16.7f, 18.5f); s.lineTo(17.5f, 6.5f);
                line(s, 10.2f, 10.5f, 10.4f, 16.5f);
                line(s, 13.8f, 10.5f, 13.6f, 16.5f);
                break;
            case CHECK:
                s.moveTo(5, 12.5f); s.lineTo(9.8f, 17.3f); s.lineTo(19, 7);
                break;
            case CLOSE:
                line(s, 6.5f, 6.5f, 17.5f, 17.5f);
                line(s, 17.5f, 6.5f, 6.5f, 17.5f);
                break;
            case DRAG:
                line(s, 5, 8, 19, 8);
                line(s, 5, 12, 19, 12);
                line(s, 5, 16, 19, 16);
                break;
            case SORT:
                line(s, 4, 6.5f, 20, 6.5f);
                line(s, 4, 12, 15, 12);
                line(s, 4, 17.5f, 10, 17.5f);
                break;
            case EDIT:
                s.moveTo(4.5f, 19.5f); s.lineTo(5.2f, 15.6f); s.lineTo(15.5f, 5.3f);
                s.quadTo(16.5f, 4.3f, 17.5f, 5.3f); s.lineTo(18.7f, 6.5f);
                s.quadTo(19.7f, 7.5f, 18.7f, 8.5f); s.lineTo(8.4f, 18.8f); s.close();
                line(s, 13.5f, 7.3f, 16.7f, 10.5f);
                break;
            case GRID:
                rrect(s, r, 4, 4, 10.5f, 10.5f, 2);
                rrect(s, r, 13.5f, 4, 20, 10.5f, 2);
                rrect(s, r, 4, 13.5f, 10.5f, 20, 2);
                rrect(s, r, 13.5f, 13.5f, 20, 20, 2);
                break;
            case LIST:
                f.addCircle(5, 6.5f, 1.3f, Path.Direction.CW);
                f.addCircle(5, 12, 1.3f, Path.Direction.CW);
                f.addCircle(5, 17.5f, 1.3f, Path.Direction.CW);
                line(s, 9, 6.5f, 20, 6.5f);
                line(s, 9, 12, 20, 12);
                line(s, 9, 17.5f, 20, 17.5f);
                break;
            case GENRE:
                s.moveTo(12.5f, 3.5f); s.lineTo(19, 3.5f);
                s.quadTo(20.5f, 3.5f, 20.5f, 5); s.lineTo(20.5f, 11.5f);
                s.lineTo(11.5f, 20.5f); s.lineTo(3.5f, 12.5f); s.close();
                f.addCircle(16.3f, 7.7f, 1.4f, Path.Direction.CW);
                break;
            case YEAR:
                rrect(s, r, 3.5f, 5.5f, 20.5f, 20.5f, 2.5f);
                line(s, 3.5f, 10, 20.5f, 10);
                line(s, 8, 3.5f, 8, 7);
                line(s, 16, 3.5f, 16, 7);
                r.set(7, 13, 10.5f, 16.5f); f.addRoundRect(r, 0.8f, 0.8f, Path.Direction.CW);
                break;
            case ALBUM_ARTIST:
                rrect(s, r, 9, 3, 15, 13.5f, 3);
                r.set(5.5f, 4.5f, 18.5f, 16.5f); s.addArc(r, 10, 160);
                line(s, 12, 16.5f, 12, 20.5f);
                line(s, 8.5f, 20.5f, 15.5f, 20.5f);
                break;
            case RECENT_ADDED:
                line(s, 12, 3.5f, 12, 14);
                poly(s, 8, 10.5f, 12, 14.5f, 16, 10.5f);
                s.moveTo(4, 14); s.lineTo(4, 17.5f); s.quadTo(4, 20.5f, 7, 20.5f);
                s.lineTo(17, 20.5f); s.quadTo(20, 20.5f, 20, 17.5f); s.lineTo(20, 14);
                break;
            case HISTORY:
                r.set(3.5f, 3.5f, 20.5f, 20.5f); s.addArc(r, 200, 290);
                poly(s, 3, 6.5f, 4.2f, 10.2f, 7.8f, 8.8f);
                s.moveTo(12, 8); s.lineTo(12, 12.3f); s.lineTo(14.8f, 14);
                break;
            case MOST_PLAYED:
                line(s, 6, 20, 6, 13);
                line(s, 12, 20, 12, 5);
                line(s, 18, 20, 18, 9.5f);
                break;
            case SETTINGS:
                line(s, 4, 7, 20, 7);
                line(s, 4, 17, 20, 17);
                f.addCircle(15, 7, 2.6f, Path.Direction.CW);
                f.addCircle(9, 17, 2.6f, Path.Direction.CW);
                break;
            case EXCLUDE:
                s.moveTo(2.5f, 12); s.quadTo(12, 2, 21.5f, 12); s.quadTo(12, 22, 2.5f, 12); s.close();
                s.addCircle(12, 12, 3, Path.Direction.CW);
                line(s, 4.5f, 4.5f, 19.5f, 19.5f);
                break;
            case IMPORT:
            case EXPORT:
                s.moveTo(9, 3.5f); s.lineTo(7, 3.5f); s.quadTo(5, 3.5f, 5, 5.5f); s.lineTo(5, 18.5f);
                s.quadTo(5, 20.5f, 7, 20.5f); s.lineTo(17, 20.5f); s.quadTo(19, 20.5f, 19, 18.5f);
                s.lineTo(19, 5.5f); s.quadTo(19, 3.5f, 17, 3.5f); s.lineTo(15, 3.5f);
                line(s, 12, 3, 12, 14.5f);
                if (type == IMPORT) poly(s, 8.5f, 11, 12, 14.5f, 15.5f, 11);
                else poly(s, 8.5f, 6.5f, 12, 3, 15.5f, 6.5f);
                break;
            case PLUS:
                line(s, 12, 5, 12, 19);
                line(s, 5, 12, 19, 12);
                break;
            case CHEVRON:
                poly(s, 9.5f, 5.5f, 16, 12, 9.5f, 18.5f);
                break;
            case REMOVE:
                s.addCircle(12, 12, 9, Path.Direction.CW);
                line(s, 8, 12, 16, 12);
                break;
            case PHONE:
                rrect(s, r, 6.5f, 2.5f, 17.5f, 21.5f, 2.5f);
                line(s, 10.5f, 18.5f, 13.5f, 18.5f);
                break;
            case SELECT:
                s.addCircle(12, 12, 9, Path.Direction.CW);
                s.moveTo(8, 12.3f); s.lineTo(10.9f, 15.2f); s.lineTo(16.3f, 9.3f);
                break;
            case RESCAN:
                r.set(4.5f, 4.5f, 19.5f, 19.5f); s.addArc(r, -60, 280);
                poly(s, 15.5f, 2.8f, 16.3f, 6.2f, 19.8f, 5.6f);
                break;
            case TIMER:
                s.addCircle(12, 13, 8, Path.Direction.CW);
                line(s, 12, 13, 12, 9);
                line(s, 9.5f, 2.5f, 14.5f, 2.5f);
                break;
            case ARROW_UP:
            case ARROW_DOWN: {
                boolean up = type == ARROW_UP;
                line(s, 12, 5, 12, 19);
                if (up) poly(s, 6.5f, 10.5f, 12, 5, 17.5f, 10.5f);
                else poly(s, 6.5f, 13.5f, 12, 19, 17.5f, 13.5f);
                break;
            }
            case HEART:
                heart(s);
                break;
            case HEART_FILLED:
                heart(f);
                break;
            case MIX:
                // two crossing arcs with a spark: songs that belong together
                r.set(3.5f, 7, 13.5f, 17); s.addArc(r, 90, 270);
                r.set(10.5f, 7, 20.5f, 17); s.addArc(r, -90, 270);
                f.addCircle(19.5f, 4.5f, 1.3f, Path.Direction.CW);
                break;
            default:
                break;
        }
        int i = type - FIRST;
        STROKES[i] = s.isEmpty() ? null : s;
        FILLS[i] = f.isEmpty() ? null : f;
        BUILT[i] = true;
    }

    private static void heart(Path p) {
        p.moveTo(12, 20);
        p.cubicTo(12, 20, 3.5f, 15, 3.5f, 9);
        p.cubicTo(3.5f, 6.3f, 5.5f, 4.5f, 7.9f, 4.5f);
        p.cubicTo(9.6f, 4.5f, 11.1f, 5.4f, 12, 6.9f);
        p.cubicTo(12.9f, 5.4f, 14.4f, 4.5f, 16.1f, 4.5f);
        p.cubicTo(18.5f, 4.5f, 20.5f, 6.3f, 20.5f, 9);
        p.cubicTo(20.5f, 15, 12, 20, 12, 20);
        p.close();
    }

    private static void star(Path p) {
        for (int k = 0; k < 10; k++) {
            double a = Math.PI * (k / 5.0) - Math.PI / 2;
            float rad = k % 2 == 0 ? 9.2f : 4f;
            float x = 12 + (float) (Math.cos(a) * rad), y = 12.8f + (float) (Math.sin(a) * rad);
            if (k == 0) p.moveTo(x, y); else p.lineTo(x, y);
        }
        p.close();
    }

    private static void line(Path p, float x1, float y1, float x2, float y2) { p.moveTo(x1, y1); p.lineTo(x2, y2); }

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
