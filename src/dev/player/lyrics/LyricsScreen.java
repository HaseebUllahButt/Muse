package dev.player.lyrics;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import dev.player.Prefs;
import dev.player.library.ArtLoader;
import dev.player.library.Song;
import dev.player.playback.Player;
import dev.player.ui.BlurBackgroundView;
import dev.player.ui.Ease;
import dev.player.ui.Icons;
import dev.player.ui.Palette;
import dev.player.ui.Ui;

/**
 * Full-screen lyrics for the current song. Follows the player by itself (track changes,
 * position, seeks). Quiet layout: a close button, the title and artist, and the lyrics over
 * a darkened blur of the cover. Pinch the lyrics to change the text size (saved).
 */
public class LyricsScreen extends FrameLayout {

    /** Saved text size factor (float, 1.0). Lives in the shared settings store. */
    public static final String PREF_TEXT_SCALE = "lyrics_text_scale";
    private static final int BG_ART_PX = 256;
    private static final long LOADING_DELAY_MS = 150;

    /** Where the screen gets the song and time from. The real app uses the Player. */
    interface Source {
        Song current();
        int position();
        boolean playing();
        void seekTo(int ms);
        /** Starts calling onTrack when the song changes and onTick on play/pause/seek. */
        void listen(Runnable onTrack, Runnable onTick);
        void unlisten();
    }

    private final Runnable onClose;
    private final Source source;
    private final BlurBackgroundView blur;
    private final LyricsView lyrics;
    private final ShimmerView shimmer;
    private final LinearLayout message;
    private final ImageView msgIcon;
    private final TextView msgTitle, msgBody, msgButton;
    private final LinearLayout header;
    private final TextView title, artist;
    private final TextView timing, adjustment;
    private final LinearLayout timingBar;
    private String timingKey;
    private int delayMs;

    private Song song;
    private int gen;
    private int statusTop, navBottom;
    private final Runnable showLoading = () -> fadeIn(shimmerView());

    /** The lyrics screen for the app's player. onClose runs when the user taps close. */
    public LyricsScreen(Context c, Runnable onClose) {
        this(c, onClose, new PlayerSource());
    }

    LyricsScreen(Context c, Runnable onClose, Source source) {
        super(c);
        Ui.init(c);
        this.onClose = onClose;
        this.source = source;
        Palette palette = Palette.get(c);
        setBackgroundColor(palette.background);
        setClickable(true); // keep touches from reaching views underneath

        blur = palette == Palette.CLASSIC ? new BlurBackgroundView(c) : null;
        if (blur != null) {
            addView(blur, match());
            View shade = new View(c);
            shade.setBackgroundColor(0x8C000000);
            addView(shade, match());
        }

        lyrics = new LyricsView(c, new LyricsView.Clock() {
            @Override public int position() { return source.position() - delayMs; }
            @Override public boolean playing() { return source.playing(); }
        }, new LyricsView.Listener() {
            @Override public void onSeek(int ms) {
                int target = Math.max(0, ms + delayMs);
                if (song != null && song.duration > 0) target = Math.min(song.duration, target);
                source.seekTo(target);
            }
            @Override public void onTextScale(float s) { Prefs.get(getContext()).edit().putFloat(PREF_TEXT_SCALE, s).apply(); }
        });
        lyrics.setTextScale(Prefs.decimal(c, PREF_TEXT_SCALE, 1f), false);
        lyrics.setAlpha(0);
        addView(lyrics, match());

        shimmer = new ShimmerView(c);
        shimmer.setAlpha(0);
        shimmer.setVisibility(GONE);
        addView(shimmer, match());

        // Message for empty and error states.
        message = new LinearLayout(c);
        message.setOrientation(LinearLayout.VERTICAL);
        message.setGravity(Gravity.CENTER_HORIZONTAL);
        message.setAlpha(0);
        message.setVisibility(GONE);
        msgIcon = new ImageView(c);
        message.addView(msgIcon, new LinearLayout.LayoutParams(Ui.dpi(44), Ui.dpi(44)));
        msgTitle = text(c, 20, Ui.TEXT_PRIMARY, true);
        msgTitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = Ui.dpi(16);
        message.addView(msgTitle, lp);
        msgBody = text(c, 14, Ui.TEXT_SECONDARY, false);
        msgBody.setGravity(Gravity.CENTER);
        msgBody.setMaxLines(3);
        lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = Ui.dpi(6);
        message.addView(msgBody, lp);
        msgButton = text(c, 15, Ui.TEXT_PRIMARY, true);
        msgButton.setPadding(Ui.dpi(22), Ui.dpi(11), Ui.dpi(22), Ui.dpi(11));
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(0x26FFFFFF);
        pill.setCornerRadius(Ui.dp(24));
        msgButton.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), pill, null));
        lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = Ui.dpi(24);
        message.addView(msgButton, lp);
        FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
        mlp.leftMargin = mlp.rightMargin = Ui.dpi(40);
        addView(message, mlp);

        // Header: close, then title and artist.
        header = new LinearLayout(c);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView x = new ImageView(c);
        x.setImageDrawable(new Chevron(Ui.dp(2)));
        x.setScaleType(ImageView.ScaleType.CENTER);
        x.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), null, new GradientDrawable() {{ setShape(OVAL); setColor(0xFFFFFFFF); }}));
        x.setContentDescription("Close lyrics");
        x.setOnClickListener(v -> { if (this.onClose != null) this.onClose.run(); });
        header.addView(x, new LinearLayout.LayoutParams(Ui.dpi(48), Ui.dpi(48)));
        LinearLayout names = new LinearLayout(c);
        names.setOrientation(LinearLayout.VERTICAL);
        title = text(c, 16, Ui.TEXT_PRIMARY, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        artist = text(c, 13, Ui.TEXT_SECONDARY, false);
        artist.setSingleLine(true);
        artist.setEllipsize(TextUtils.TruncateAt.END);
        names.addView(title);
        names.addView(artist);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, -2, 1);
        nlp.leftMargin = Ui.dpi(8);
        nlp.rightMargin = Ui.dpi(8);
        header.addView(names, nlp);
        timing = control("Timing", v -> showTiming(timingBarVisible() ? GONE : VISIBLE));
        timing.setVisibility(INVISIBLE);
        header.addView(timing, new LinearLayout.LayoutParams(-2, Ui.dpi(48)));
        addView(header, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        timingBar = new LinearLayout(c);
        timingBar.setGravity(Gravity.CENTER);
        timingBar.setVisibility(GONE);
        timingBar.addView(control("Earlier", v -> adjust(delayMs - 100)));
        adjustment = text(c, 15, Ui.TEXT_PRIMARY, true);
        adjustment.setGravity(Gravity.CENTER);
        timingBar.addView(adjustment, new LinearLayout.LayoutParams(Ui.dpi(80), -2));
        timingBar.addView(control("Later", v -> adjust(delayMs + 100)));
        timingBar.addView(control("Reset", v -> adjust(0)));
        addView(timingBar, new FrameLayout.LayoutParams(-1, Ui.dpi(48), Gravity.TOP));

        setOnApplyWindowInsetsListener((v, in) -> {
            applyInsets(in);
            return in;
        });
        applyPadding();
    }

    private TextView control(String label, OnClickListener click) {
        TextView button = text(getContext(), 15, Ui.TEXT_PRIMARY, true);
        button.setText(label);
        button.setGravity(Gravity.CENTER);
        button.setPadding(Ui.dpi(12), 0, Ui.dpi(12), 0);
        button.setMinHeight(Ui.dpi(48));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.RIPPLE), null, null));
        button.setOnClickListener(click);
        return button;
    }

    private boolean timingBarVisible() { return timingBar.getVisibility() == VISIBLE; }

    private void showTiming(int visibility) {
        timingBar.setVisibility(visibility);
        timing.setText(visibility == VISIBLE ? "Done" : "Timing");
        applyPadding();
    }

    private void adjust(int ms) {
        if (song == null) return;
        delayMs = Math.max(-30000, Math.min(30000, ms));
        var edit = getContext().getSharedPreferences("lyrics_timing", Context.MODE_PRIVATE).edit();
        if (delayMs == 0) edit.remove(timingKey);
        else edit.putInt(timingKey, delayMs);
        edit.apply();
        updateTiming();
    }

    private void updateTiming() {
        adjustment.setText(delayMs == 0 ? "0.0 s" : String.format(java.util.Locale.ROOT, "%+.1f s", delayMs / 1000f));
        lyrics.timingChanged();
    }

    // ---------------------------------------------------------------- lifecycle

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        // The parent may consume insets before they reach us, so read them from the window too.
        WindowInsets in = getRootWindowInsets();
        if (in != null) applyInsets(in);
        source.listen(this::onTrack, lyrics::invalidate);
        onTrack();
    }

    @Override protected void onDetachedFromWindow() {
        source.unlisten();
        removeCallbacks(showLoading);
        gen++;
        super.onDetachedFromWindow();
    }

    private void applyInsets(WindowInsets in) {
        int top = dev.player.Compat.insets(in, dev.player.Compat.STATUS | dev.player.Compat.CUTOUT).top;
        int bottom = dev.player.Compat.insets(in, dev.player.Compat.NAV).bottom;
        if (top == statusTop && bottom == navBottom) return;
        statusTop = top;
        navBottom = bottom;
        applyPadding();
    }

    private void applyPadding() {
        int side = Ui.dpi(28);
        header.setPadding(Ui.dpi(8), statusTop + Ui.dpi(6), Ui.dpi(8), Ui.dpi(6));
        int headerH = statusTop + Ui.dpi(6 + 48 + 6);
        ((FrameLayout.LayoutParams) timingBar.getLayoutParams()).topMargin = headerH;
        timingBar.requestLayout();
        if (timingBarVisible()) headerH += Ui.dpi(48);
        lyrics.setPadding(side, headerH, side, navBottom + Ui.dpi(8));
        shimmer.setPadding(side, headerH + Ui.dpi(120), side, navBottom);
        ((FrameLayout.LayoutParams) message.getLayoutParams()).bottomMargin = Ui.dpi(48);
        message.requestLayout();
    }

    // ---------------------------------------------------------------- song and lyrics

    private void onTrack() {
        Song s = source.current();
        if (s != null && song != null && s.id == song.id && s.path.equals(song.path)) { load(false); return; }
        song = s;
        showTiming(GONE);
        timing.setVisibility(INVISIBLE);
        gen++;
        removeCallbacks(showLoading);
        if (s == null) {
            title.setText("");
            artist.setText("");
            if (blur != null) blur.setArt(null, null, false);
            lyrics.setDoc(null, null);
            showMessage(Icons.SONG, "Nothing playing", "Play a song to see its lyrics.", null, null);
            return;
        }
        timingKey = s.sharedKey(getContext());
        delayMs = getContext().getSharedPreferences("lyrics_timing", Context.MODE_PRIVATE).getInt(timingKey, 0);
        updateTiming();
        title.setText(s.title);
        artist.setText(s.artist);
        if (blur != null) ArtLoader.get(getContext()).load(s, BG_ART_PX, b -> { if (song == s) blur.setArt(s.id, b, false); });
        load(false);
    }

    private void load(boolean forceOnline) {
        Song s = song;
        if (s == null) return;
        int g = ++gen;
        fadeOut(lyrics);
        fadeOut(message);
        removeCallbacks(showLoading);
        postDelayed(showLoading, forceOnline ? 0 : LOADING_DELAY_MS);
        Lyrics.load(getContext(), s, forceOnline, r -> {
            if (g != gen) return;
            removeCallbacks(showLoading);
            fadeOut(shimmer);
            show(r);
        });
    }

    private void show(Lyrics.Result r) {
        boolean onlineOn = Prefs.bool(getContext(), Prefs.LYRICS_ONLINE, true);
        switch (r.status) {
            case Lyrics.FOUND:
                timing.setVisibility(VISIBLE);
                message.setVisibility(GONE);
                lyrics.setDoc(r.doc, footer(r.source), song.duration);
                lyrics.setTranslationY(Ui.dp(24));
                fadeIn(lyrics);
                lyrics.animate().translationY(0).setDuration(420).setInterpolator(Ease.OUT_CUBIC).start();
                break;
            case Lyrics.INSTRUMENTAL:
                lyrics.setDoc(null, null);
                showMessage(Icons.SONG, "Instrumental", "This song has no words.", null, null);
                break;
            case Lyrics.ERROR:
                lyrics.setDoc(null, null);
                showMessage(Icons.LYRICS, "Can't reach the lyrics service",
                        "Check your internet connection and try again.", "Try again", v -> load(true));
                break;
            default:
                lyrics.setDoc(null, null);
                String body = r.onlineTried || onlineOn ? ""
                        : "Search online for timed lyrics.";
                showMessage(Icons.LYRICS, "No timed lyrics available", body, "Search online", v -> load(true));
                break;
        }
    }


    private static String footer(int src) {
        switch (src) {
            case Lyrics.SRC_TAGS: return "Lyrics from the song file";
            case Lyrics.SRC_FILE: return "Lyrics from a .lrc file";
            case Lyrics.SRC_ONLINE: return "Lyrics from LRCLIB";
            default: return null;
        }
    }

    private void showMessage(int icon, String t, String body, String button, View.OnClickListener click) {
        removeCallbacks(showLoading);
        fadeOut(shimmer);
        fadeOut(lyrics);
        timing.setVisibility(INVISIBLE);
        showTiming(GONE);
        msgIcon.setImageDrawable(Icons.make(getContext(), icon, 0x99FFFFFF, 44));
        msgTitle.setText(t);
        msgBody.setVisibility(body.isEmpty() ? GONE : VISIBLE);
        msgBody.setText(body);
        msgBody.setVisibility(body == null ? GONE : VISIBLE);
        msgButton.setText(button);
        msgButton.setVisibility(button == null ? GONE : VISIBLE);
        msgButton.setOnClickListener(click);
        message.setTranslationY(Ui.dp(12));
        message.animate().translationY(0).setDuration(380).setInterpolator(Ease.OUT_CUBIC).start();
        fadeIn(message);
    }

    private View shimmerView() { return shimmer; }

    private static void fadeIn(View v) {
        v.animate().cancel();
        v.setVisibility(VISIBLE);
        v.animate().alpha(1).setDuration(260).setInterpolator(Ease.OUT_CUBIC).withEndAction(null).start();
    }

    private static void fadeOut(View v) {
        if (v.getVisibility() != VISIBLE) return;
        v.animate().cancel();
        v.animate().alpha(0).setDuration(140).setInterpolator(Ease.DECEL1)
                .withEndAction(() -> { if (v.getAlpha() == 0) v.setVisibility(v instanceof LyricsView ? INVISIBLE : GONE); }).start();
    }

    // ---------------------------------------------------------------- small helpers

    private static FrameLayout.LayoutParams match() { return new FrameLayout.LayoutParams(-1, -1); }

    private static TextView text(Context c, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        t.setIncludeFontPadding(false);
        return t;
    }

    /** Downward chevron for the close button (the screen slides down to close). */
    private static final class Chevron extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final int size = Ui.dpi(24);

        Chevron(float stroke) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(stroke);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setColor(0xFFFFFFFF);
        }

        @Override public void draw(Canvas c) {
            float w = getBounds().width(), h = getBounds().height();
            float l = getBounds().left, t = getBounds().top;
            path.reset();
            path.moveTo(l + w * 0.22f, t + h * 0.38f);
            path.lineTo(l + w * 0.5f, t + h * 0.64f);
            path.lineTo(l + w * 0.78f, t + h * 0.38f);
            c.drawPath(path, p);
        }

        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setAlpha(int a) { p.setAlpha(a); }
        @Override public void setColorFilter(ColorFilter cf) { p.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** The app's player as the source. */
    private static final class PlayerSource implements Source, Player.Listener {
        private Runnable onTrack, onTick;

        @Override public Song current() { return Player.get().getCurrent(); }
        @Override public int position() { return Player.get().getPosition(); }
        @Override public boolean playing() { return Player.get().isPlaying(); }
        @Override public void seekTo(int ms) { Player.get().seekTo(ms); }

        @Override public void listen(Runnable onTrack, Runnable onTick) {
            this.onTrack = onTrack;
            this.onTick = onTick;
            Player.get().addListener(this);
        }

        @Override public void unlisten() { Player.get().removeListener(this); }

        @Override public void onDetailsChanged(Song s) { if (onTrack != null) onTrack.run(); }
        @Override public void onTrackChanged(Song s, int direction) { if (onTrack != null) onTrack.run(); if (onTick != null) onTick.run(); }
        @Override public void onPlayStateChanged(boolean playing) { if (onTick != null) onTick.run(); }
        @Override public void onSeeked(int ms) { if (onTick != null) onTick.run(); }
    }
}
