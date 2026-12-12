package dev.player.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.os.Looper;
import android.util.LruCache;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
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
 * Library list (spec 6.3, 6.4): a ListView of custom-drawn rows under a fixed top bar, a header that scrolls with
 * the rows (big title or any custom view), the fast-scroll bar, a now-playing row background, async art, an empty
 * state, drag-to-reorder by a handle and swipe-to-remove. Pure UI: data comes in through
 * setters, actions go out via listeners.
 */
public class LibraryListView extends FrameLayout {

    /** Plain row data. Fields are public; set them before setRows. */
    public static class Row {
        /** Art shapes: track (18 dp radius), album (8 dp), circle (artists, genres...). */
        public static final int TRACK = 0, ALBUM = 1, CIRCLE = 2;
        /** Row sizes: normal 70 dp with art, small 56 dp with 32 dp art, text-only 64 dp. */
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
        /** Placeholder icon (an Icons or LibIcons type) when there is no art; -1 = pick from the shape. */
        public int icon = -1;
        /** Shows a drag handle on the right (needs a DragListener). */
        public boolean handle;
        public Runnable lyrics;
        /** Text the letter bar files this row under (defaults to the title). */
        public String sortKey;
        /** Label for the fast-scroll popup in thumb mode (defaults to the letter). */
        public String scrollLabel;
        /** Free slot for the owner. */
        public Object tag;
        /** Set while the row is being dragged; it draws as an empty slot. */
        boolean ghost;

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

    /** Drag-to-reorder by the row handle. The list moves the row in its own list as the finger moves. */
    public interface DragListener {
        /** The dragged row was dropped: it moved from one index to another (indexes into the rows list). */
        void onMove(int from, int to);
    }

    /** Swipe a row sideways to remove it. */
    public interface SwipeListener {
        boolean canSwipe(int pos);
        /** The row flew off screen; remove it from the data now. */
        void onSwiped(int pos);
    }

    /** Fast-scroll modes for setFastScrollMode. */
    public static final int FAST_NONE = -2, FAST_AUTO = -1, FAST_THUMB = FastScrollView.MODE_THUMB,
            FAST_LETTERS = FastScrollView.MODE_LETTERS;

    private static final long NP_FADE_MS = 250;
    private static final LinearInterpolator LINEAR = new LinearInterpolator();
    private static final int STATUS_SCRIM = 0x50000000;
    @SuppressWarnings("unchecked")
    private static final LruCache<Object, Bitmap>[] CACHES = new LruCache[2];

    private final LibRowStyle style;
    private final ListView list;
    private final LibHeaderView titleHeader;
    private View header;
    private final LibTopBar bar;
    private final FrameLayout emptyWrap;
    private final LibEmptyView empty;
    private boolean emptySet;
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
    private DragListener dragListener;
    private SwipeListener swipeListener;
    private Runnable onScrollStart;
    private java.util.function.IntConsumer pressListener;
    private boolean barVisible = true;
    private int topInset = -1, bottomInset, bottomReserve = Ui.dpi(100), extraTop;
    private int scrollState = AbsListView.OnScrollListener.SCROLL_STATE_IDLE;

    // touch: drag and swipe
    private final int slop;
    private float downX, downY, lastY;
    private int swipePos = -1;
    private View swipeView;
    private boolean swiping;
    private VelocityTracker velocity;
    private int dragFrom = -1, dragCur = -1;
    private Bitmap dragBmp;
    private float dragTop, grabOffset;
    private final Paint dragPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint dragBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF dragRect = new RectF();

    public LibraryListView(Context c) {
        super(c);
        style = new LibRowStyle(c);
        scrim.setColor(STATUS_SCRIM);
        npAnim = new NavAnim(1, NP_FADE_MS, LINEAR, this::onNpFrame);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        dragBg.setColor(0xFF2E2E2E);
        dragBg.setShadowLayer(Ui.dp(10), 0, Ui.dp(3), 0xAA000000);

        list = new ListView(c);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new ColorDrawable(0));
        list.setCacheColorHint(0);
        list.setVerticalScrollBarEnabled(false);
        list.setFastScrollEnabled(false);
        list.setClipToPadding(false);
        list.setItemsCanFocus(false);
        list.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        titleHeader = new LibHeaderView(c);
        header = titleHeader;
        list.addHeaderView(header, null, false);
        empty = new LibEmptyView(c);
        empty.setVisibility(GONE);
        emptyWrap = new FrameLayout(c);
        emptyWrap.addView(empty, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        emptyWrap.setLayoutParams(new AbsListView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        list.addFooterView(emptyWrap, null, false);
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, position, id) -> {
            int i = position - list.getHeaderViewsCount();
            if (listener != null && i >= 0 && i < rows.size() && !rows.get(i).isHeader) listener.onRowClick(i, rows.get(i));
        });
        list.setOnItemLongClickListener((p, v, position, id) -> {
            int i = position - list.getHeaderViewsCount();
            if (listener == null || i < 0 || i >= rows.size() || rows.get(i).isHeader) return false;
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            listener.onRowLongClick(i, rows.get(i));
            return true;
        });
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int s) {
                scrollState = s;
                if (s != SCROLL_STATE_IDLE && fast != null) fast.awake();
                if (s == SCROLL_STATE_TOUCH_SCROLL && onScrollStart != null) onScrollStart.run();
            }

            @Override public void onScroll(AbsListView v, int first, int visible, int total) {
                updateFast(visible, total);
                updateBar();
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

        bar = new LibTopBar(c);
        addView(bar, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        setWillNotDraw(false);
        applyPadding();
    }

    // ---------------- public API ----------------

    /** Replaces all rows (also rebuilds the letter index). The list keeps its scroll position. */
    public void setRows(List<Row> newRows) {
        rows = newRows != null ? newRows : new ArrayList<>();
        int[] sec = new int[rows.size()];
        for (int i = 0; i < sec.length; i++) {
            Row r = rows.get(i);
            sec[i] = r.isHeader ? -1 : LibSections.sectionOf(r.sortKey != null ? r.sortKey : r.title);
        }
        firstRowOfSection = LibSections.firstRows(sec);
        sortedByTitle = LibSections.sorted(sec);
        for (HashSet<Object> m : missing) m.clear();
        applyFastMode();
        updateEmpty();
        adapter.notifyDataSetChanged();
    }

    /** Returns the current rows. */
    public List<Row> getRows() { return rows; }

    /** Redraws visible rows after row fields (checked, meta...) changed without a new list. */
    public void refreshRows() {
        for (int i = 0, n = list.getChildCount(); i < n; i++) {
            View v = list.getChildAt(i);
            if (v instanceof LibRowView) ((LibRowView) v).bind(((LibRowView) v).row, cachedFor(((LibRowView) v).row, ((LibRowView) v).type));
        }
    }

    /** Sets the big title (and an optional small line under it, e.g. "120 tracks"); also the bar title. */
    public void setTitle(CharSequence title, CharSequence subtitle) {
        titleHeader.set(title, subtitle);
        bar.setTitle(title);
    }

    /** Replaces the big-title header with a custom view that scrolls with the rows (null = back to the title). */
    public void setHeaderView(View v) {
        View next = v == null ? titleHeader : v;
        if (next == header) return;
        list.removeHeaderView(header);
        header = next;
        if (next.getLayoutParams() == null || !(next.getLayoutParams() instanceof AbsListView.LayoutParams))
            next.setLayoutParams(new AbsListView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        list.addHeaderView(next, null, false);
    }

    /** The fixed bar at the top (back button, title, actions). */
    public LibTopBar getTopBar() { return bar; }

    /** Hides the top bar (the page draws its own); extraTopPx is then kept free above the rows instead. */
    public void setTopBarVisible(boolean on, int extraTopPx) {
        barVisible = on;
        extraTop = extraTopPx;
        bar.setVisibility(on ? VISIBLE : GONE);
        applyPadding();
    }

    /** Message shown when there are no rows; iconType -1 = spinner, button may be null. */
    public void setEmpty(int iconType, CharSequence title, CharSequence msg, CharSequence button, Runnable action) {
        empty.set(iconType, title, msg, button, action);
        emptySet = true;
        updateEmpty();
    }

    /** Removes the empty message. */
    public void clearEmpty() { emptySet = false; updateEmpty(); }

    private void updateEmpty() { empty.setVisibility(emptySet && rows.isEmpty() ? VISIBLE : GONE); }

    /** Sets the async art loader. */
    public void setArtLoader(ArtLoader l) { loader = l; }

    /** Sets the row action listener. */
    public void setListener(Listener l) { listener = l; }

    /** Enables drag-to-reorder for rows with handle=true (null turns it off). */
    public void setDragListener(DragListener l) { dragListener = l; }

    /** Enables swipe-to-remove (null turns it off). */
    public void setSwipeListener(SwipeListener l) { swipeListener = l; }

    /** Runs r when the user starts scrolling with a finger (used to hide the keyboard). */
    public void setOnScrollStart(Runnable r) { onScrollStart = r; }

    /** Marks the row whose id (or artKey) equals key as now playing; the background fades over 250 ms. */
    public void setNowPlaying(Object key) {
        if (key == null ? style.npKey == null : key.equals(style.npKey)) return;
        style.npPrevKey = style.npKey;
        style.npKey = key;
        boolean show = isAttachedToWindow() && isShown();
        if (show) npAnim.start(0, 1, NP_FADE_MS, LINEAR, null);
        else npAnim.snap(1);
    }

    /** Picks FAST_AUTO (letters when rows are sorted by sortKey/title, else thumb), FAST_THUMB, FAST_LETTERS or FAST_NONE. */
    public void setFastScrollMode(int mode) { fastMode = mode; applyFastMode(); }

    /** Overrides the system bar insets in px (normally read from window insets). */
    public void setInsets(int top, int bottom) { topInset = top; bottomInset = bottom; applyPadding(); }

    /** Space kept free above the bottom inset for the nav card, px (default 100 dp: two-row card). */
    public void setBottomReserve(int px) { bottomReserve = px; applyPadding(); }

    /** Jumps to the top. */
    public void scrollToTop() { list.setSelection(0); }

    /** Jumps so the given row index sits at the top. */
    public void scrollToRow(int i) { list.setSelectionFromTop(i + list.getHeaderViewsCount(), 0); }

    /** Jumps so the given row sits about a third of the way down the screen. */
    public void scrollToRowCentered(int i) {
        int h = getHeight() > 0 ? getHeight() : getResources().getDisplayMetrics().heightPixels;
        list.setSelectionFromTop(i + list.getHeaderViewsCount(), list.getPaddingTop() + h / 4);
    }

    /**
     * Writes where row i's art is drawn, in relativeTo's coordinates (for the cover growing out of the row).
     * Returns false when the row is off screen or has no art.
     */
    public boolean getRowArtRect(int i, View relativeTo, RectF out) {
        View v = viewOfRow(i);
        if (!(v instanceof LibRowView) || v.getWidth() == 0) return false;
        ((LibRowView) v).getArtRect(out);
        if (out.isEmpty()) return false;
        int[] a = new int[2], b = new int[2];
        v.getLocationInWindow(a);
        relativeTo.getLocationInWindow(b);
        out.offset(a[0] - b[0], a[1] - b[1]);
        return true;
    }

    /** Called with the row index as soon as a finger lands on a row (before it becomes a tap), e.g. to preload. */
    public void setOnRowPressed(java.util.function.IntConsumer l) { pressListener = l; }

    /** True if row i is on screen, clear of the top bar and the bottom reserve. */
    public boolean isRowFullyVisible(int i) {
        View v = viewOfRow(i);
        return v != null && v.getTop() >= list.getPaddingTop() && v.getBottom() <= list.getHeight() - list.getPaddingBottom();
    }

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
        bar.setTopInset(top);
        int listTop = barVisible ? top + Ui.dpi(LibTopBar.HEIGHT_DP) : top + extraTop;
        list.setPadding(0, listTop, 0, bottomInset + bottomReserve);
        invalidate();
    }

    @Override protected void dispatchDraw(Canvas c) {
        super.dispatchDraw(c);
        if (dragBmp != null) {
            float r = Ui.dp(28);
            dragRect.set(style.npLeft, dragTop + style.npTopBottom, getWidth() - style.npRight,
                    dragTop + dragBmp.getHeight() - style.npTopBottom);
            c.drawRoundRect(dragRect, r, r, dragBg);
            c.drawBitmap(dragBmp, 0, dragTop, dragPaint);
        }
        int top = topInset >= 0 ? topInset : 0;
        if (top > 0 && !barVisible) c.drawRect(0, 0, getWidth(), top, scrim);
    }

    private void updateBar() {
        if (!barVisible || bar == null) return; // the scroll listener fires once before the bar exists
        float t = 1f;
        if (list.getFirstVisiblePosition() == 0 && list.getChildCount() > 0) {
            View c0 = list.getChildAt(0);
            float h = Math.max(1, Math.min(c0.getHeight(), Ui.dp(90)) * 0.8f);
            t = (list.getPaddingTop() - c0.getTop()) / h;
        }
        bar.setScrolled(t);
    }

    // ---------------- now playing ----------------

    private void onNpFrame() {
        style.npT = npAnim.value;
        for (int i = 0, n = list.getChildCount(); i < n; i++) list.getChildAt(i).invalidate();
    }

    // ---------------- fast scroll ----------------

    private void applyFastMode() {
        int m = fastMode;
        if (m == FAST_NONE) { fast.setScrollable(false); return; }
        if (m == FAST_AUTO) m = sortedByTitle && rows.size() > 0 ? FAST_LETTERS : FAST_THUMB;
        fast.setMode(m);
    }

    private void updateFast(int visible, int total) {
        if (fast == null) return; // the scroll listener fires once before fast exists
        if (fastMode == FAST_NONE || list.getChildCount() == 0 || total == 0) { fast.setScrollable(false); return; }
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
        return i < rows.size() ? style.heightOf(typeOf(rows.get(i))) : Math.max(1, emptyWrap.getHeight());
    }

    private String scrollToFraction(float f) {
        int count = list.getCount();
        if (count == 0) return null;
        float exact = f * Math.max(0, count - list.getChildCount());
        int pos = Math.min(count - 1, (int) exact);
        int y = -Math.round((exact - pos) * heightOfPosition(pos));
        list.setSelectionFromTop(pos, y + list.getPaddingTop());
        int i = pos - list.getHeaderViewsCount();
        if (i < 0) i = 0;
        // label of the first real row at or after this position
        for (; i < rows.size(); i++) {
            Row r = rows.get(i);
            if (r.isHeader) continue;
            if (r.scrollLabel != null) return r.scrollLabel;
            return LibSections.LABELS[LibSections.sectionOf(r.sortKey != null ? r.sortKey : r.title)];
        }
        return null;
    }

    // ---------------- drag and swipe ----------------

    /** Row index under a y position in this view, or -1. */
    private int rowAt(float y) {
        int p = list.pointToPosition(Ui.dpi(40), Math.round(y - list.getTop()));
        if (p == AbsListView.INVALID_POSITION) return -1;
        int i = p - list.getHeaderViewsCount();
        return i >= 0 && i < rows.size() ? i : -1;
    }

    private View viewOfRow(int i) {
        int idx = i + list.getHeaderViewsCount() - list.getFirstVisiblePosition();
        return idx >= 0 && idx < list.getChildCount() ? list.getChildAt(idx) : null;
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        if (pressListener != null && e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            int p = rowAt(e.getY());
            if (p >= 0 && !rows.get(p).isHeader) pressListener.accept(p);
        }
        if (dragListener == null && swipeListener == null) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                downX = e.getX();
                downY = e.getY();
                swiping = false;
                swipePos = -1;
                int pos = rowAt(downY);
                if (pos < 0 || rows.get(pos).isHeader) return false;
                if (dragListener != null && rows.get(pos).handle && downX >= getWidth() - style.handleW - Ui.dp(8)
                       ) {
                    return startDrag(pos, downY);
                }
                if (swipeListener != null) {
                    swipePos = pos;
                    swipeView = viewOfRow(pos);
                    if (velocity == null) velocity = VelocityTracker.obtain();
                    velocity.clear();
                    velocity.addMovement(e);
                }
                return false;
            }
            case MotionEvent.ACTION_MOVE: {
                if (swipePos < 0 || swipeView == null) return false;
                if (velocity != null) velocity.addMovement(e);
                float dx = e.getX() - downX, dy = e.getY() - downY;
                if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx)) { swipePos = -1; return false; }
                if (Math.abs(dx) > slop && Math.abs(dx) > 2 * Math.abs(dy) && swipeListener.canSwipe(swipePos)) {
                    swiping = true;
                    downX = e.getX() - Math.signum(dx) * slop;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                }
                return false;
            }
            default:
                return false;
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (dragFrom >= 0) { onDragTouch(e); return true; }
        if (swiping) { onSwipeTouch(e); return true; }
        return super.onTouchEvent(e);
    }

    private boolean startDrag(int pos, float y) {
        View v = viewOfRow(pos);
        if (v == null || v.getWidth() == 0 || v.getHeight() == 0) return false;
        Bitmap b = Bitmap.createBitmap(v.getWidth(), v.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        boolean np = false;
        v.draw(c);
        dragBmp = b;
        dragTop = v.getTop() + list.getTop();
        grabOffset = y - dragTop;
        dragFrom = dragCur = pos;
        lastY = y;
        rows.get(pos).ghost = true;
        v.invalidate();
        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
        invalidate();
        return !np;
    }

    private void onDragTouch(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                lastY = e.getY();
                dragTo(lastY);
                removeCallbacks(autoScroll);
                postOnAnimation(autoScroll);
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                endDrag();
                break;
            default:
                break;
        }
    }

    private void dragTo(float y) {
        float min = list.getPaddingTop() - Ui.dp(8), max = getHeight() - list.getPaddingBottom() - (dragBmp != null ? dragBmp.getHeight() : 0) + Ui.dp(8);
        dragTop = Ease.clamp(y - grabOffset, min, Math.max(min, max));
        int h = dragBmp != null ? dragBmp.getHeight() : 0;
        int target = rowAt(dragTop + h / 2f);
        if (target >= 0 && target != dragCur && !rows.get(target).isHeader && rows.get(target).handle) {
            Row r = rows.remove(dragCur);
            rows.add(target, r);
            dragCur = target;
            adapter.notifyDataSetChanged();
        }
        invalidate();
    }

    private final Runnable autoScroll = new Runnable() {
        @Override public void run() {
            if (dragFrom < 0) return;
            float edge = Ui.dp(72);
            float top = list.getPaddingTop() + edge, bottom = getHeight() - list.getPaddingBottom() - edge;
            int speed = 0;
            if (lastY < top) speed = -Math.round(Ui.dp(14) * Ease.clamp((top - lastY) / edge, 0.2f, 1.5f));
            else if (lastY > bottom) speed = Math.round(Ui.dp(14) * Ease.clamp((lastY - bottom) / edge, 0.2f, 1.5f));
            if (speed != 0 && list.canScrollVertically(speed)) {
                list.scrollListBy(speed);
                dragTo(lastY);
                postOnAnimation(this);
            }
        }
    };

    private void endDrag() {
        removeCallbacks(autoScroll);
        int from = dragFrom, to = dragCur;
        if (to >= 0 && to < rows.size()) rows.get(to).ghost = false;
        for (Row r : rows) r.ghost = false;
        dragFrom = dragCur = -1;
        dragBmp = null;
        adapter.notifyDataSetChanged();
        invalidate();
        if (from != to && from >= 0 && dragListener != null) dragListener.onMove(from, to);
    }

    private void onSwipeTouch(MotionEvent e) {
        if (velocity != null) velocity.addMovement(e);
        View v = swipeView;
        float w = Math.max(1, getWidth());
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getX() - downX;
                if (v != null) {
                    v.setTranslationX(dx);
                    v.setAlpha(1f - Ease.clamp(Math.abs(dx) / w, 0, 1) * 0.8f);
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                swiping = false;
                float dx = e.getX() - downX;
                float vx = 0;
                if (velocity != null) { velocity.computeCurrentVelocity(1000); vx = velocity.getXVelocity(); }
                boolean fling = Math.abs(vx) > Ui.dp(900) && Math.signum(vx) == Math.signum(dx);
                boolean commit = e.getActionMasked() == MotionEvent.ACTION_UP && (Math.abs(dx) > w * 0.35f || fling);
                final int pos = swipePos;
                swipePos = -1;
                if (v == null) break;
                if (commit) {
                    v.animate().translationX(Math.signum(dx == 0 ? 1 : dx) * w).alpha(0f).setDuration(160)
                            .setInterpolator(Ease.DECEL1).withEndAction(() -> {
                                v.setTranslationX(0);
                                v.setAlpha(1f);
                                if (swipeListener != null) swipeListener.onSwiped(pos);
                            }).start();
                } else {
                    v.animate().translationX(0).alpha(1f).setDuration(220).setInterpolator(Ease.DECEL2).start();
                }
                break;
            }
            default:
                break;
        }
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

    private Bitmap cachedFor(Row r, int type) {
        boolean wantsArt = type == LibRowStyle.TYPE_NORMAL || type == LibRowStyle.TYPE_SMALL;
        return wantsArt && r != null && r.artKey != null ? cache(bucketOf(type)).get(r.artKey) : null;
    }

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
        missing[bucket].remove(key); // a downloaded cover arrived later: never blank it again
        cache(bucket).put(key, bmp);
        for (int i = 0, n = list.getChildCount(); i < n; i++) {
            View v = list.getChildAt(i);
            if (v instanceof LibRowView) {
                LibRowView rv = (LibRowView) v;
                if (bucketOf(rv.type) == bucket) rv.offerArt(key, bmp);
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
            v.setTranslationX(0);
            v.setAlpha(1f);
            Bitmap cached = cachedFor(r, type);
            v.bind(r, cached);
            boolean wantsArt = type == LibRowStyle.TYPE_NORMAL || type == LibRowStyle.TYPE_SMALL;
            if (wantsArt && cached == null && r.artKey != null) requestArt(r.artKey, type);
            return v;
        }
    }
}
