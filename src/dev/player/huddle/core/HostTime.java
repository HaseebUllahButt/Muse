package dev.player.huddle.core;

/**
 * The room's place in the song. Some phones stop their own speaker for 0.2 to 0.4 s when the
 * microphone opens or closes. Only the host slips then, so the room keeps its time and the
 * host catches up. Without this, every listener restarts the song to follow the slip.
 */
public final class HostTime {
    /** A smaller change is normal speaker drift, which listeners follow without a restart. */
    static final long DRIFT_US = 40_000;
    /** A larger change is a jump or a long stop. The whole room follows it. */
    static final long SLIP_US = 1_500_000;
    private static final long CONFIRM_NS = 200_000_000L, WINDOW_NS = 20_000_000_000L;
    private static final int TRIES = 4;

    private String key = "";
    private long posUs, atNs, slippedNs, windowNs;
    private int tries;

    /** Forget the place after a jump, a pause or a song change. */
    public void clear() { key = ""; slippedNs = 0; }

    /** The song is at posUs when the clock reads atNs. atNs may be in the future. */
    public void set(String song, long pos, long at) { key = song; posUs = pos; atNs = at; slippedNs = 0; }

    public boolean known(String song) { return !key.isEmpty() && key.equals(song); }
    public long positionUs(long now) { return posUs + (now - atNs) / 1000; }
    /** The moment the room reaches this place. */
    public long timeAt(long pos) { return atNs + (pos - posUs) * 1000; }

    /** The place to tell the listeners, given where this phone's own speaker is. */
    public long share(String song, long speakerUs, long now) {
        long late = known(song) ? Math.abs(speakerUs - positionUs(now)) : 0;
        if (!known(song) || late <= DRIFT_US || late > SLIP_US
                || slippedNs != 0 && now - slippedNs > CONFIRM_NS && !canCatchUp(now)) {
            set(song, speakerUs, now);
            return speakerUs;
        }
        if (slippedNs == 0) slippedNs = Math.max(1, now);
        return positionUs(now);
    }

    public boolean slipped() { return slippedNs != 0; }

    /** True once a slip lasts, so one odd speaker reading never moves the music. */
    public boolean mustCatchUp(long now) { return slippedNs != 0 && now - slippedNs >= CONFIRM_NS && canCatchUp(now); }

    /** A speaker that keeps slipping sets the time again after a few tries. */
    private boolean canCatchUp(long now) { return tries < TRIES || now - windowNs > WINDOW_NS; }

    public void catchingUp(long now) {
        if (tries == 0 || now - windowNs > WINDOW_NS) { windowNs = now; tries = 0; }
        tries++;
        slippedNs = 0;
    }
}
