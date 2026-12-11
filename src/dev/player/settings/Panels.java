package dev.player.settings;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.Locale;

import dev.player.library.Library;
import dev.player.library.Song;
import dev.player.ui.Icons;
import dev.player.ui.PanelFrame;
import dev.player.ui.Ui;

/** Small full-screen pages: About, Song info and "coming soon" stand-ins. */
public final class Panels {
    private Panels() {}

    /** A stand-in page for a feature that is not on this branch yet. */
    public static View comingSoon(Context c, String title, int icon, String text, Runnable onClose) {
        PanelFrame p = new PanelFrame(c, title, onClose);
        LinearLayout b = p.body();
        b.setGravity(Gravity.CENTER_HORIZONTAL);
        b.addView(bigIcon(c, icon), iconLp(96));
        TextView t = text(c, text, 16, Ui.TEXT_SECONDARY, false);
        t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dpi(20);
        b.addView(t, lp);
        return p;
    }

    /** The About page. */
    public static View about(Context c, Runnable onClose) {
        PanelFrame p = new PanelFrame(c, "About", onClose);
        LinearLayout b = p.body();
        b.setGravity(Gravity.CENTER_HORIZONTAL);
        ImageView icon = new ImageView(c);
        icon.setImageResource(c.getApplicationInfo().icon);
        b.addView(icon, iconLp(112));
        TextView name = text(c, "Player", 28, Ui.TEXT_PRIMARY, true);
        LinearLayout.LayoutParams nl = wrap();
        nl.topMargin = Ui.dpi(16);
        b.addView(name, nl);
        String version = "1.0";
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            if (pi.versionName != null) version = pi.versionName;
        } catch (Exception ignored) { }
        b.addView(text(c, "Version " + version, 14, Ui.TEXT_SECONDARY, false), wrap());

        Library lib = Library.get();
        LinearLayout card = card(c, b);
        infoRow(c, card, "Songs", String.valueOf(lib.songs().size()));
        infoRow(c, card, "Albums", String.valueOf(lib.albums().size()));
        infoRow(c, card, "Artists", String.valueOf(lib.artists().size()));
        infoRow(c, card, "Folders", String.valueOf(lib.folders().size()));

        TextView about = text(c, "A personal music player with a swipeable cover, a wave seek bar and a "
                + "blurred art background. Built with plain Android, no extra libraries.", 14, Ui.TEXT_SECONDARY, false);
        about.setGravity(Gravity.CENTER);
        about.setLineSpacing(Ui.dp(3), 1f);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        al.topMargin = Ui.dpi(24);
        al.leftMargin = al.rightMargin = Ui.dpi(12);
        b.addView(about, al);
        return p;
    }

    /** Song details: tags, length, format, size and where the file is. */
    public static View songInfo(Context c, Song s, Runnable onClose) {
        PanelFrame p = new PanelFrame(c, "Song info", onClose);
        LinearLayout b = p.body();
        TextView title = text(c, s.title, 22, Ui.TEXT_PRIMARY, true);
        title.setPadding(Ui.dpi(4), Ui.dpi(8), Ui.dpi(4), 0);
        b.addView(title);
        TextView artist = text(c, s.artist, 15, Ui.TEXT_SECONDARY, false);
        artist.setPadding(Ui.dpi(4), Ui.dpi(4), Ui.dpi(4), 0);
        b.addView(artist);

        File f = new File(s.path);
        boolean exists = f.exists();
        if (!exists) {
            TextView warn = text(c, "  The file for this song is missing. It may have been moved or deleted.", 14, Ui.WARN, false);
            warn.setCompoundDrawablesRelative(Icons.make(c, Icons.WARNING, Ui.WARN, 18), null, null, null);
            warn.setBackground(Ui.rounded(0x26FFB74D, 16));
            warn.setPadding(Ui.dpi(14), Ui.dpi(10), Ui.dpi(14), Ui.dpi(10));
            LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            wl.topMargin = Ui.dpi(16);
            b.addView(warn, wl);
        }

        LinearLayout card = card(c, b);
        infoRow(c, card, "Album", s.album);
        infoRow(c, card, "Album artist", s.albumArtist);
        infoRow(c, card, "Genre", s.genre);
        if (s.year > 0) infoRow(c, card, "Year", String.valueOf(s.year));
        if (s.track > 0) infoRow(c, card, "Track", (s.disc > 0 ? s.disc + "." : "") + s.track);
        infoRow(c, card, "Length", time(s.duration));

        card = card(c, b);
        int dot = s.path.lastIndexOf('.');
        infoRow(c, card, "Format", dot >= 0 ? s.path.substring(dot + 1).toUpperCase(Locale.ROOT) : "Unknown");
        if (exists) infoRow(c, card, "File size", size(f.length()));
        infoRow(c, card, "File", s.fileName());
        infoRow(c, card, "Folder", s.folder);
        return p;
    }

    // ---------------- helpers ----------------

    private static String time(long ms) {
        long sec = Math.max(0, ms / 1000);
        return sec >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60)
                : String.format(Locale.ROOT, "%d:%02d", sec / 60, sec % 60);
    }

    private static String size(long bytes) {
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private static ImageView bigIcon(Context c, int icon) {
        ImageView iv = new ImageView(c);
        iv.setImageDrawable(Icons.make(c, icon, Ui.TEXT_PRIMARY, 44));
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setBackground(Ui.rounded(Ui.SURFACE, 48));
        return iv;
    }

    private static LinearLayout.LayoutParams iconLp(int dp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dpi(dp), Ui.dpi(dp));
        lp.topMargin = Ui.dpi(48);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        return lp;
    }

    private static LinearLayout.LayoutParams wrap() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        return lp;
    }

    private static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private static LinearLayout card(Context c, LinearLayout parent) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.rounded(Ui.NAV_CARD, Ui.R_PILL));
        card.setPadding(0, Ui.dpi(6), 0, Ui.dpi(6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dpi(20);
        parent.addView(card, lp);
        return card;
    }

    private static void infoRow(Context c, LinearLayout card, String label, String value) {
        if (value == null || value.isEmpty()) value = "—";
        LinearLayout r = new LinearLayout(c);
        r.setPadding(Ui.dpi(20), Ui.dpi(10), Ui.dpi(20), Ui.dpi(10));
        TextView l = text(c, label, 14, Ui.TEXT_META, false);
        r.addView(l, new LinearLayout.LayoutParams(Ui.dpi(104), LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView v = text(c, value, 14, Ui.TEXT_PRIMARY, false);
        v.setTextIsSelectable(true);
        r.addView(v, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(r);
    }
}
