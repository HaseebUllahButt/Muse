package dev.player.audio;

/** An immutable set of colours for the now-playing screen. All values are opaque ARGB ints. */
public final class Colors {
    public final int background;
    public final int accent;
    public final int textPrimary;
    public final int textSecondary;
    public final int waveformPlayed;
    public final int waveformUnplayed;

    /** Neutral dark grey with a soft blue accent, for songs without art. */
    public static final Colors FALLBACK =
            ColorMath.finish(ColorMath.FALLBACK_BACKGROUND, ColorMath.FALLBACK_ACCENT);

    public Colors(int background, int accent, int textPrimary, int textSecondary,
                  int waveformPlayed, int waveformUnplayed) {
        this.background = background;
        this.accent = accent;
        this.textPrimary = textPrimary;
        this.textSecondary = textSecondary;
        this.waveformPlayed = waveformPlayed;
        this.waveformUnplayed = waveformUnplayed;
    }

    /**
     * Mixes two palettes: fraction 0 gives {@code from}, 1 gives {@code to}. Use it from a
     * ValueAnimator to fade between songs. Null counts as {@link #FALLBACK}.
     */
    public static Colors blend(Colors from, Colors to, float fraction) {
        if (from == null) from = FALLBACK;
        if (to == null) to = FALLBACK;
        if (!(fraction > 0f)) return from;
        if (fraction >= 1f) return to;
        return new Colors(
                ColorMath.blend(from.background, to.background, fraction),
                ColorMath.blend(from.accent, to.accent, fraction),
                ColorMath.blend(from.textPrimary, to.textPrimary, fraction),
                ColorMath.blend(from.textSecondary, to.textSecondary, fraction),
                ColorMath.blend(from.waveformPlayed, to.waveformPlayed, fraction),
                ColorMath.blend(from.waveformUnplayed, to.waveformUnplayed, fraction));
    }

    @Override public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Colors)) return false;
        Colors c = (Colors) o;
        return background == c.background && accent == c.accent && textPrimary == c.textPrimary
                && textSecondary == c.textSecondary && waveformPlayed == c.waveformPlayed
                && waveformUnplayed == c.waveformUnplayed;
    }

    @Override public int hashCode() {
        int h = background;
        h = 31 * h + accent;
        h = 31 * h + textPrimary;
        h = 31 * h + textSecondary;
        h = 31 * h + waveformPlayed;
        return 31 * h + waveformUnplayed;
    }

    @Override public String toString() {
        return String.format("Colors{bg=#%08X accent=#%08X text=#%08X text2=#%08X played=#%08X unplayed=#%08X}",
                background, accent, textPrimary, textSecondary, waveformPlayed, waveformUnplayed);
    }
}
