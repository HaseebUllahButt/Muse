package dev.player.huddle;

import android.content.Context;
import android.media.AudioManager;
import android.os.SystemClock;

import dev.player.huddle.core.GuestCore;
import dev.player.huddle.core.HostCore;
import dev.player.huddle.core.RoomVolume;

/** One connection only. Joining a room never grants control of this phone. */
final class HuddleVolume {
    private static final int MUSIC = AudioManager.STREAM_MUSIC;
    private final AudioManager audio;
    private final Latency latency;
    private final HostCore host;
    private final GuestCore guest;
    private RoomVolume level = RoomVolume.OFF, local = RoomVolume.OFF;
    private String output, note = "";
    private long nextCheck;

    HuddleVolume(Context context, Latency latency, HostCore host, GuestCore guest) {
        audio = context.getSystemService(AudioManager.class);
        this.latency = latency;
        this.host = host;
        this.guest = guest;
    }

    boolean hosting() { return host != null; }
    boolean enabled() { return local.shared(); }
    boolean visible() { return hosting() || level.shared(); }
    RoomVolume level() { return level; }

    String hint() {
        if (!note.isEmpty()) return note;
        if (hosting()) {
            if (!enabled()) return "Let guests choose to match your media volume.";
            int count = 0;
            for (HostCore.Member m : host.members) if (m.matchingVolume) count++;
            return count == 0 ? "No guests are matching yet."
                    : count == 1 ? "1 guest is matching." : count + " guests are matching.";
        }
        if (!enabled()) return "Let the host change your phone’s media volume. Use your volume buttons to stop matching.";
        return "Your phone is at " + local.onScale(100) + "%. Change your volume to stop matching.";
    }

    private RoomVolume read() {
        int max = audio.getStreamMaxVolume(MUSIC);
        if (max <= 0 || audio.isVolumeFixed()) return RoomVolume.OFF;
        return new RoomVolume(audio.getStreamVolume(MUSIC), max);
    }

    void enable(boolean on) {
        note = "";
        if (!on) { stop(""); return; }
        if (!visible()) return;
        output = latency.outputId();
        local = read();
        if (!enabled()) { stop("This phone has a fixed media volume."); return; }
        if (hosting()) publish();
        else if (apply(level.onScale(local.max()))) guest.matchingVolume(true);
    }

    private void stop(String reason) {
        note = reason;
        local = RoomVolume.OFF;
        if (hosting()) publish();
        else guest.matchingVolume(false);
    }

    private void publish() {
        level = local;
        host.shareVolume(level);
    }

    void slide(int step) {
        if (hosting() && enabled() && sameOutput() && apply(step)) publish();
    }

    private boolean apply(int step) {
        if (local.step() == step) return true;
        try {
            audio.setStreamVolume(MUSIC, step, 0);
            local = read();
            if (enabled() && local.step() == step) return true;
        } catch (SecurityException ignored) { }
        stop("Android blocked this volume change.");
        return false;
    }

    void receive(RoomVolume offered) {
        level = offered;
        if (!offered.shared()) { local = RoomVolume.OFF; note = ""; return; }
        // Always check for a local adjustment before writing, even between ticks.
        if (enabled() && stillMatching()) apply(level.onScale(local.max()));
    }

    private boolean sameOutput() {
        if (output.equals(latency.outputId())) return true;
        stop("Your audio output changed. Turn this back on when ready.");
        return false;
    }

    private boolean stillMatching() {
        if (!sameOutput()) return false;
        if (local.equals(read())) return true;
        stop("You changed your volume. Turn matching back on when ready.");
        return false;
    }

    /** Called from the existing room clock, including while the screen is off. */
    void check() {
        if (!enabled() || SystemClock.elapsedRealtime() < nextCheck) return;
        nextCheck = SystemClock.elapsedRealtime() + 500;
        if (!hosting()) { stillMatching(); return; }
        if (!sameOutput()) return;
        RoomVolume current = read();
        if (!current.equals(local)) {
            local = current;
            publish();
        }
    }
}
