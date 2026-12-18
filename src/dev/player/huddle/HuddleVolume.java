package dev.player.huddle;

import android.content.Context;
import android.media.AudioManager;
import android.os.SystemClock;

import dev.player.huddle.core.GuestCore;
import dev.player.huddle.core.HostCore;
import dev.player.huddle.core.RoomVolume;
import dev.player.huddle.core.VolumeGroups.Group;

import java.util.Collections;
import java.util.List;

/** Only a tap on this phone can select a group. A new connection starts with no selection. */
final class HuddleVolume {
    private static final int MUSIC = AudioManager.STREAM_MUSIC;
    private final AudioManager audio;
    private final Latency latency;
    private final HostCore host;
    private final GuestCore guest;
    private List<Group> groups = Collections.emptyList();
    private RoomVolume local = RoomVolume.OFF;
    private int selected;
    private String output, note = "";
    private long nextCheck;

    HuddleVolume(Context context, Latency latency, HostCore host, GuestCore guest) {
        audio = context.getSystemService(AudioManager.class);
        this.latency = latency;
        this.host = host;
        this.guest = guest;
    }

    boolean hosting() { return host != null; }
    List<Group> groups() { return groups; }
    Group selected() { return find(selected); }
    String note() { return note; }

    private Group find(int id) {
        for (Group g : groups) if (g.id() == id) return g;
        return null;
    }

    private RoomVolume read() {
        int max = audio.getStreamMaxVolume(MUSIC);
        if (max <= 0 || audio.isVolumeFixed()) return RoomVolume.OFF;
        return new RoomVolume(audio.getStreamVolume(MUSIC), max);
    }

    boolean create(String name) {
        RoomVolume initial = read();
        if (!initial.shared()) initial = new RoomVolume(0, 100);
        int id = host.volumes.add(name, initial);
        if (id == 0) return false;
        boolean first = groups.isEmpty();
        receive(host.volumes.view());
        if (first) join(id);
        return true;
    }

    void end(int id) {
        host.volumes.end(id);
        receive(host.volumes.view());
    }

    List<HostCore.Member> candidates(int id) { return host.volumes.candidates(id); }

    void delegate(int id, HostCore.Member member) {
        host.volumes.delegate(id, member);
        receive(host.volumes.view());
    }

    void join(int id) {
        Group g = find(id);
        if (g == null || id == selected) return;
        output = latency.outputId();
        local = read();
        if (!local.shared()) { leave("This phone has a fixed media volume."); return; }
        note = "";
        if (apply(g.level())) select(id);
    }

    void leave(String reason) {
        note = reason;
        local = RoomVolume.OFF;
        if (selected != 0) select(0);
    }

    private void select(int id) {
        selected = id;
        if (hosting()) {
            host.volumes.join(null, id);
            groups = host.volumes.view();
        } else guest.joinVolume(id);
    }

    int steps(int id) { return selected == id ? local.max() : 100; }

    void slide(int id, int step) {
        Group g = find(id);
        if (g == null || !g.control() || step < 0 || step > steps(id)) return;
        RoomVolume level = new RoomVolume(step, steps(id));
        if (hosting()) {
            host.volumes.adjust(null, id, level);
            receive(host.volumes.view());
        } else if (selected == id) guest.setVolume(id, level);
    }

    private boolean apply(RoomVolume level) {
        int step = level.onScale(local.max());
        if (local.step() == step) return true;
        try {
            audio.setStreamVolume(MUSIC, step, 0);
            local = read();
            if (local.shared() && local.step() == step) return true;
        } catch (SecurityException ignored) { }
        leave("Android blocked this volume change.");
        return false;
    }

    void receive(List<Group> update) {
        if (groups == update) return;
        Group previous = selected();
        groups = update;
        if (selected == 0) return;
        Group g = selected();
        if (g == null) { leave(""); return; }
        if (previous != null && previous.level().equals(g.level())) return;
        // Check for local changes even between ticks. A remote slider must not undo a button press.
        if (sameOutput() && local.equals(read())) apply(g.level());
        else if (selected != 0) leave("You changed your volume. Matching stopped.");
    }

    private boolean sameOutput() {
        if (output.equals(latency.outputId())) return true;
        leave("Your audio output changed. Matching stopped.");
        return false;
    }

    void check() {
        if (selected == 0 || SystemClock.elapsedRealtime() < nextCheck) return;
        nextCheck = SystemClock.elapsedRealtime() + 500;
        if (!sameOutput()) return;
        RoomVolume current = read();
        if (current.equals(local)) return;
        if (hosting() && selected().control() && current.shared()) {
            local = current;
            host.volumes.adjust(null, selected, current);
            receive(host.volumes.view());
        } else leave("You changed your volume. Matching stopped.");
    }
}
