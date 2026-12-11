package dev.player.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.LinearInterpolator;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ListView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.function.Consumer;

/**
 * Library list (spec 6.3, 6.4): a ListView of custom-drawn rows, a big scrolling title on top, the fast-scroll bar,
 * a now-playing row background and async art. Pure UI: data comes in through setters, actions go out via Listener.
 */
public class LibraryListView extends FrameLayout {

    /** Plain row data. Fields are public; set them before setRows. */
    public static class Row {
        /** Art shapes: track (18 dp radius), album (8 dp), circle (artists, genres...). */
        public static final int TRACK = 0, ALBUM = 1, CIRCLE = 2;
        /** Row sizes: normal 96 dp with art, small 56 dp with 32 dp art, text-only 64 dp. */
        public static final int NORMAL = 0, SMALL = 1, TEXT_ONLY = 2;

        public String title, subtitle, meta;
        public int artShape = TRACK;
        /** Key handed to the ArtLoader; null = no art (placeholder icon). */
        public Object artKey;
        /** Identity used by setNowPlaying; falls back to artKey when null. */
        public Object id;
        /** Track number shown in a 28 sp column; 0 = none. */
        public int trackNo;
        /** Section separator row (32 dp, not clickable). */
        public boolean isHeader;
        public int style = NORMAL;
        /** Placeholder icon (an Icons type) when there is no art; -1 = pick from the shape. */
        public int icon = -1;

        /** Empty row; fill the fields. */
        public Row() {}

        /** Row with the common fields. */
        public Row(String title, String subtitle, String meta, int artShape, Object artKey) {
            this.title = title; this.subtitle = subtitle; this.meta = meta; this.artShape = artShape; this.artKey = artKey;
        }

        /** Makes a section separator row. */
        public static Row header(String title) {
            Row r = new Row();
            r.title = title;
            r.isHeader = true;
            return r;
        }
    }

    /** Loads art off the main thread and calls cb (from any thread) with the bitmap, or null if there is none. */
    public interface ArtLoader {
        /** Loads art for key, about sizePx square. */
        void load(Object key, int sizePx, Consumer<Bitmap> cb);
    }

    /** Row actions. pos is the index into the list given to setRows. */
    public interface Listener {
        /** A row was tapped. */
        void onRowClick(int pos, Row row);
        /** A row was long-pressed. */
        void onRowLongClick(int pos, Row row);
    }

    /** Fast-scroll modes for setFastScrollMode. */
    public static final int FAST_AUTO = -1, FAST_THUMB = FastScrollView.MODE_THUMB, FAST_LETTERS = FastScrollView.MODE_LETTERS;

    private static final long NP_FADE_MS = 250;
    private static final LinearInterpolator LINEAR = new LinearInterpolator();
    private static final int STATUS_SCRIM = 0x50000000;
    @SuppressWarnings("unchecked")
    private static final LruCache<Object, Bitmap>[] CACHES = new LruCache[2];

    private final LibRowStyle style;
    private final ListView list;
    private final LibHeaderView header;
    private FastScrollView fast;
    private final Adapter adapter = new Adapter();
    private final Paint scrim = new Paint();
    private final NavAnim npAnim;
    @SuppressWarnings("unchecked")
    private final HashSet<Object>[] pending = new HashSet[]{new HashSet<>(), new HashSet<>()};
    @SuppressWarnings("unchecked")
    private final HashSet<Object>[] missing = new HashSet[]{new HashSet<>(), new HashSet<>()};

    private List<Row> rows = new ArrayList<>();
    private int[] firstRowOfSection = new int[LibSections.COUNT];
    private boolean sortedByTitle;
    private int fastMode = FAST_AUTO;
    private ArtLoader loader;
    private Listener listener;
    private int topInset = -1, bottomInset, bottomReserve = Ui.dpi(100);
    private int scrollState = AbsListView.OnScrollListener.SCROLL_STATE_IDLE;

    public LibraryListView(Context c) {
        super(c);
        style = new LibRowStyle(c);
        scrim.setColor(STATUS_SCRIM);
        npAnim = new NavAnim(1, NP_FADE_MS, LINEAR, this::onNpFrame);

        list = new ListView(c);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new ColorDrawable(0));
        list.setCacheColorHint(0);
        list.setVerticalScrollBarEnabled(false);
        list.setFastScrollEnabled(false);
        list.setClipToPadding(false);
        list.setItemsCanFocus(false);
        header = new LibHeaderView(c);
        list.addHeaderView(header, null, false);
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, position, id) -> {
            int i = position - list.getHeaderViewsCount();
            if (listener != null && i >= 0 && i < rows.size() && !rows.get(i).isHeader) listener.onRowClick(i, rows.get(i));
        });
        list.setOnItemLongClickListener((p, v, position, id) -> {
            int i = position - list.getHeaderViewsCount();
            if (listener == null || i < 0 || i >= rows.size() || rows.get(i).isHeader) return false;
            listener.onRowLongClick(i, rows.get(i));
            return true;
        });
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int s) {
                scrollState = s;
                if (s != SCROLL_STATE_IDLE && fast != null) fast.awake();
            }

            @Override public void onScroll(AbsListView v, int first, int visible, int total) {
                updateFast(visible, total);
            }
        });
        addView(list, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        fast = new FastScrollView(c);
        fast.setCallback(new FastScrollView.Callback() {
            @Override public String onThumbDrag(float f) { return scrollToFraction(f); }
            @Override public void onLetter(int section) {
                int r = LibSections.resolve(firstRowOfSection, section);
                if (r >= 0) list.setSelectionFromTop(r + list.getHeaderViewsCount(), 0);
            }
            @Override public void onScrollTop() { list.setSelection(0); }
        });
        addView(fast, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        setWillNotDraw(false);
        applyPadding();
    }

    // ---------------- public API ----------------

    /** Replaces all rows (also rebuilds the letter index). */
    public void setRows(List<Row> newRows) {
        rows = newRows != null ? newRows : new ArrayList<>();
        int[] sec = new int[rows.size()];
        for (int i = 0; i < sec.length; i++) {
            Row r = rows.get(i);
            sec[i] = r.isHeader ? -1 : LibSections.sectionOf(r.title);
        }
        firstRowOfSection = LibSections.firstRows(sec);
        sortedByTitle = LibSections.sorted(sec);
        for (HashSet<Object> m : missing) m.clear();
        applyFastMode();
        adapter.notifyDataSetChanged();
    }

    /** Returns the current rows. */
    public List<Row> getRows() { return rows; }

    /** Sets the big title (and an optional small line under it, e.g. "120 tracks"). */
    public void setTitle(CharSequence title, CharSequence subtitle) { header.set(title, subtitle); }

    /** Sets the async art loader. */
    public void setArtLoader(ArtLoader l) { loader = l; }

    /** Sets the row action listener. */
    public void setListener(Listener l) { listener = l; }

    /** Marks the row whose id (or artKey) equals key as now playing; the background fades over 250 ms. */
    public void setNowPlaying(Object key) {
        if (key == null ? style.npKey == null : key.equals(style.npKey)) return;
        style.npPrevKey = style.npKey;
        style.npKey = key;
        boolean show = isAttachedToWindow() && isShown();
        if (show) npAnim.start(0, 1, NP_FADE_MS, LINEAR, null);
        else npAnim.snap(1);
    }

    /** Picks FAST_AUTO (letters when rows are sorted by title, else thumb), FAST_THUMB or FAST_LETTERS. */
    public void setFastScrollMode(int mode) { fastMode = mode; applyFastMode(); }

    /** Overrides the system bar insets in px (normally read from window insets). */
    public void setInsets(int top, int bottom) { topInset = top; bottomInset = bottom; applyPadding(); }

    /** Space kept free above the bottom inset for the nav card, px (default 100 dp: two-row card). */
    public void setBottomReserve(int px) { bottomReserve = px; applyPadding(); }

    /** Jumps to the top. */
    public void scrollToTop() { list.setSelection(0); }

    /** Jumps so the given row index sits at the top. */
    public void scrollToRow(int i) { list.setSelectionFromTop(i + list.getHeaderViewsCount(), 0); }

    /** The inner ListView, for state save/restore and similar. */
    public ListView getListView() { return list; }

    // ---------------- insets, scrim ----------------

    @Override public WindowInsets onApplyWindowInsets(WindowInsets in) {
        Insets s = in.getInsets(WindowInsets.Type.systemBars());
        topInset = s.top;
        bottomInset = s.bottom;
        applyPadding();
        return in;
    }

    private void applyPadding() {
        int top = topInset >= 0 ? topInset : Ui.dpi(24);
        list.setPadding(0, top, 0, bottomInset + bottomReserve);
        invalidate();
    }

    @Override protected void dispatchDraw(Canvas c) {
        super.dispatchDraw(c);
        int top = topInset >= 0 ? topInset : 0;
        if (top > 0) c.drawRect(0, 0, getWidth(), top, scrim);
    }

    // ---------------- now playing ----------------

    private void onNpFrame() {
        style.npT = npAnim.value;
        for (int i = 0, n = list.getChildCount(); i < n; i++) list.getChildAt(i).invalidate();
    }

    // ---------------- fast scroll ----------------

    private void applyFastMode() {
        int m = fastMode;
        if (m == FAST_AUTO) m = sortedByTitle && rows.size() > 0 ? FAST_LETTERS : FAST_THUMB;
        fast.setMode(m);
    }

    private void updateFast(int visible, int total) {
        if (fast == null) return; // the scroll listener fires once before fast exists
        if (list.getChildCount() == 0 || total == 0) { fast.setScrollable(false); return; }
        fast.setScrollable(total > visible * 2 + 1);
        fast.setScrollFraction(scrollFraction());
        if (scrollState != AbsListView.OnScrollListener.SCROLL_STATE_IDLE) fast.awake();
    }

    private float scrollFraction() {
        if (!list.canScrollVertically(-1)) return 0;
        if (!list.canScrollVertically(1)) return 1;
        View c0 = list.getChildAt(0);
        int first = list.getFirstVisiblePosition();
        float partial = c0.getHeight() > 0 ? (list.getPaddingTop() - c0.getTop()) / (float) c0.getHeight() : 0;
        float range = Math.max(1, list.getCount() - list.getChildCount());
        return Ease.clamp((first + Ease.clamp(partial, 0, 1)) / range, 0, 1);
    }

    private int heightOfPosition(int pos) {
        int hc = list.getHeaderViewsCount();
        if (pos < hc) return Math.max(1, header.getHeight());
        int i = pos - hc;
        return i < rows.size() ? style.heightOf(typeOf(rows.get(i))) : style.hNormal;
    }

    private String scrollToFraction(float f) {
        int count = list.getCount();
        if (count == 0) return null;
        float exact = f * Math.max(0, count - list.getChildCount());
        int pos = Math.min(count - 1, (int) exact);
        int y = -Math.round((exact - pos) * heightOfPosition(pos));
        list.setSelectionFromTop(pos, y);
        int i = pos - list.getHeaderViewsCount();
        if (i < 0) i = 0;
        // label of the first real row at or after this position
        for (; i < rows.size(); i++) if (!rows.get(i).isHeader) return LibSections.LABELS[LibSections.sectionOf(rows.get(i).title)];
        return null;
    }

    // ---------------- art ----------------

    private static LruCache<Object, Bitmap> cache(int bucket) {
        synchronized (CACHES) {
            if (CACHES[bucket] == null) {
                long max = Runtime.getRuntime().maxMemory() / 8;
                int size = (int) Math.min(max * (bucket == 0 ? 3 : 1) / 4, 96L * 1024 * 1024);
                CACHES[bucket] = new LruCache<Object, Bitmap>(Math.max(size, 4 * 1024 * 1024)) {
                    @Override protected int sizeOf(Object k, Bitmap v) { return v.getAllocationByteCount(); }
                };
            }
            return CACHES[bucket];
        }
    }

    private static int bucketOf(int type) { return type == LibRowStyle.TYPE_SMALL ? 1 : 0; }

    private void requestArt(Object key, int type) {
        if (loader == null || key == null) return;
        int b = bucketOf(type);
        if (pending[b].contains(key) || missing[b].contains(key)) return;
        pending[b].add(key);
        loader.load(key, Math.round(style.artSizeOf(type)), bmp -> deliver(b, key, bmp));
    }

    private void deliver(int bucket, Object key, Bitmap bmp) {
        if (Looper.myLooper() != Looper.getMainLooper()) { post(() -> deliver(bucket, key, bmp)); return; }
        pending[bucket].remove(key);
        if (bmp == null) { missing[bucket].add(key); return; }
        cache(bucket).put(key, bmp);
        for (int i = 0, n = list.getChildCount(); i < n; i++) {
            View v = list.getChildAt(i);
            if (v instanceof LibRowView) {
                LibRowView rv = (LibRowView) v;
                if (bucketOf(rv.type) == bucket && key.equals(rv.artKey())) rv.setArt(bmp, true);
            }
        }
    }

    // ---------------- adapter ----------------

    private static int typeOf(Row r) {
        if (r.isHeader) return LibRowStyle.TYPE_HEADER;
        if (r.style == Row.SMALL) return LibRowStyle.TYPE_SMALL;
        if (r.style == Row.TEXT_ONLY) return LibRowStyle.TYPE_TEXT;
        return LibRowStyle.TYPE_NORMAL;
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int p) { return rows.get(p); }
        @Override public long getItemId(int p) { return p; }
        @Override public int getViewTypeCount() { return LibRowStyle.TYPE_COUNT; }
        @Override public int getItemViewType(int p) { return typeOf(rows.get(p)); }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int p) { return !rows.get(p).isHeader; }

        @Override public View getView(int p, View convert, ViewGroup parent) {
            Row r = rows.get(p);
            int type = typeOf(r);
            LibRowView v = convert instanceof LibRowView && ((LibRowView) convert).type == type
                    ? (LibRowView) convert : new LibRowView(getContext(), style, type);
            Bitmap cached = null;
            boolean wantsArt = type == LibRowStyle.TYPE_NORMAL || type == LibRowStyle.TYPE_SMALL;
            if (wantsArt && r.artKey != null) cached = cache(bucketOf(type)).get(r.artKey);
            v.bind(r, cached);
            if (wantsArt && cached == null && r.artKey != null) requestArt(r.artKey, type);
            return v;
        }
    }
}
